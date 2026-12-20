package com.example.engine

import android.content.Context
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Dedicated parser for X-COM: Enforcer .xcm (and .unr) map files.
 * Mirrors app/src/main/cpp/engine/ue1/xcm_bsp_parser.cpp:
 *  1. UE1 v69 package containers (0x9E2A83C1) with UModel BSP trees.
 *  2. UE1 v69 package containers with UPolys brush polygon fallback.
 *  3. Standalone XCM1 binary BSP containers (magic "XCM1" / 0x314D4358).
 *  4. Header hex diagnostics for unrecognized variants.
 */
object XcmBspParser {

    const val XCM1_MAGIC: UInt = 0x314D4358u // "XCM1" little-endian
    const val XCM_FLAG_UE_Z_UP: UInt = 0x00000001u
    private const val RF_HAS_STACK = 0x02000000u

    data class XcmParseResult(
        val format: XcmFormat = XcmFormat.UNKNOWN,
        val scene: BspScene? = null,
        val packageReport: Ue1PackageReport? = null,
        val referencedPackages: List<String> = emptyList(),
        val diagnosticHex: String = "",
        val error: String = ""
    ) {
        val ok: Boolean get() = scene != null
    }

    fun detectFormat(bytes: ByteArray): XcmFormat {
        if (bytes.size < 4) return XcmFormat.UNKNOWN
        val magic = Ue1PackageParser.LittleEndianReader(bytes).readU32()
        return when (magic) {
            UE1_PACKAGE_MAGIC -> XcmFormat.UE1_PACKAGE_BSP
            XCM1_MAGIC -> XcmFormat.XCM_STANDALONE_BSP
            else -> XcmFormat.UNKNOWN
        }
    }

    fun parseBytes(
        bytes: ByteArray,
        mapLabel: String,
        worldScale: Float = 1f / 64f
    ): XcmParseResult {
        val fmt = detectFormat(bytes)
        val diagHex = hexPreview(bytes, 32)

        if (fmt == XcmFormat.UE1_PACKAGE_BSP) {
            val pkg = Ue1PackageParser.parseWithBestBackend(bytes, mapLabel)
            if (!pkg.valid) {
                return XcmParseResult(
                    format = fmt,
                    packageReport = pkg,
                    diagnosticHex = diagHex,
                    error = "Invalid UE1 .xcm package: ${pkg.error}"
                )
            }

            // 1. Primary UE1 UModel BSP tree
            val bspRes = Ue1BspParser.extractBspScene(bytes, pkg, worldScale)
            if (bspRes.ok && bspRes.scene != null) {
                val rawScene = bspRes.scene
                val vCount = rawScene.batches.sumOf { it.vertexCount }
                val scene = rawScene.copy(
                    polygonCount = rawScene.nodeCount,
                    vertexCount = vCount,
                    formatLabel = XcmFormat.UE1_PACKAGE_BSP.label
                )
                return XcmParseResult(
                    format = XcmFormat.UE1_PACKAGE_BSP,
                    scene = scene,
                    packageReport = pkg,
                    referencedPackages = collectReferencedPackages(scene),
                    diagnosticHex = diagHex
                )
            }

            // 2. Fallback: UPolys brush polygon export
            val polysRes = extractUe1Polys(bytes, pkg, worldScale)
            if (polysRes.ok && polysRes.scene != null) {
                return XcmParseResult(
                    format = XcmFormat.UE1_POLYS_BRUSH,
                    scene = polysRes.scene,
                    packageReport = pkg,
                    referencedPackages = collectReferencedPackages(polysRes.scene),
                    diagnosticHex = diagHex
                )
            }

            return XcmParseResult(
                format = fmt,
                packageReport = pkg,
                diagnosticHex = diagHex,
                error = "${bspRes.error} | Polys fallback: ${polysRes.error}"
            )
        }

        if (fmt == XcmFormat.XCM_STANDALONE_BSP) {
            val standalone = parseXcm1Standalone(bytes, mapLabel, worldScale)
            return if (standalone.scene != null) {
                XcmParseResult(
                    format = XcmFormat.XCM_STANDALONE_BSP,
                    scene = standalone.scene,
                    referencedPackages = collectReferencedPackages(standalone.scene),
                    diagnosticHex = diagHex
                )
            } else {
                XcmParseResult(
                    format = fmt,
                    diagnosticHex = diagHex,
                    error = standalone.error
                )
            }
        }

        return XcmParseResult(
            format = XcmFormat.UNKNOWN,
            diagnosticHex = diagHex,
            error = "Unrecognized .xcm header (expected UE1 0x9E2A83C1 or XCM1 0x314D4358). First bytes: $diagHex"
        )
    }

    /**
     * Resolves a map file (.xcm or .unr) through the case-insensitive VFS, parses its BSP geometry,
     * and returns both the parsed result and raw bytes for local texture decoding.
     */
    fun loadFromVfs(
        context: Context,
        vfs: Ue1Vfs,
        mapQuery: String,
        worldScale: Float = 1f / 64f
    ): Pair<XcmParseResult, ByteArray?> {
        val entry = vfs.resolveMap(mapQuery)
            ?: return XcmParseResult(
                error = "Map not found in case-insensitive VFS: $mapQuery"
            ) to null

        val bytes = runCatching { vfs.readEntryBytes(context, entry) }.getOrElse { err ->
            return XcmParseResult(
                error = err.message ?: "Failed to read ${entry.virtualPath}"
            ) to null
        }

        return parseBytes(bytes, entry.virtualPath, worldScale) to bytes
    }

    /**
     * Resolves embedded local P8 textures and external .utx texture packages referenced by a parsed
     * .xcm/.unr scene using the case-insensitive VFS.
     */
    fun collectTexturesFromVfs(
        context: Context,
        vfs: Ue1Vfs,
        mapBytes: ByteArray,
        result: XcmParseResult
    ): List<Ue1DecodedTexture> {
        val allTextures = ArrayList<Ue1DecodedTexture>()
        result.packageReport?.let { pkg ->
            if (pkg.valid) {
                allTextures += Ue1TextureDecoder.decodeAllP8Textures(mapBytes, pkg, "local")
            }
        }
        for (pkgName in result.referencedPackages) {
            val utxEntry = vfs.resolve("Textures/$pkgName.utx")
                ?: vfs.resolve("$pkgName.utx")
                ?: continue
            runCatching {
                val utxBytes = vfs.readEntryBytes(context, utxEntry)
                val utxReport = Ue1PackageParser.parseBytes(utxBytes, utxEntry.virtualPath)
                if (utxReport.valid) {
                    allTextures += Ue1TextureDecoder.decodeAllP8Textures(
                        rawBytes = utxBytes,
                        pkg = utxReport,
                        packagePrefix = pkgName
                    )
                }
            }
        }
        return allTextures
    }

    private fun extractUe1Polys(
        rawBytes: ByteArray,
        pkg: Ue1PackageReport,
        worldScale: Float
    ): Ue1BspParser.BspParseResult {
        val polyExports = pkg.exports.filter {
            it.classLabel == "Polys" && it.serialSize > 0 && it.serialOffset >= 0
        }
        if (polyExports.isEmpty()) {
            return Ue1BspParser.BspParseResult(
                error = "No UModel or UPolys geometry exports found in UE1 .xcm package."
            )
        }

        val batches = LinkedHashMap<String, MutableBatch>()
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE
        var totalPolys = 0
        var totalTriangles = 0
        var totalVertices = 0

        for (exp in polyExports) {
            val start = exp.serialOffset
            val end = start + exp.serialSize
            if (start < 0 || start >= rawBytes.size || end > rawBytes.size) continue

            val reader = Ue1PackageParser.LittleEndianReader(rawBytes.copyOfRange(start, end))
            if ((exp.objectFlags and RF_HAS_STACK) != 0u) {
                val node = reader.readCompactIndex() ?: continue
                reader.readCompactIndex() ?: continue
                if (reader.remaining < 12) continue
                reader.readU32(); reader.readU32(); reader.readI32()
                if (node != 0) reader.readCompactIndex() ?: continue
            }

            Ue1BspParser.parseTaggedProperties(reader, pkg) ?: continue
            if (reader.remaining < 8) continue
            val numPolys = reader.readI32()
            reader.readI32() // maxPolys
            if (numPolys <= 0 || numPolys > 200_000) continue

            for (p in 0 until numPolys) {
                val numVerts = reader.readCompactIndex() ?: break
                if (numVerts < 0 || numVerts > 64 || reader.remaining < (4 + numVerts) * 12) break

                val base = readVec3(reader)
                val normal = readVec3(reader)
                val texU = readVec3(reader)
                val texV = readVec3(reader)
                val ueVerts = Array(numVerts) { readVec3(reader) }

                if (reader.remaining < 4) break
                val polyFlags = reader.readU32()
                reader.readCompactIndex() ?: break // Actor
                val texRef = reader.readCompactIndex() ?: break
                reader.readCompactIndex() ?: break // ItemName
                reader.readCompactIndex() ?: break // iLink
                reader.readCompactIndex() ?: break // iBrushPoly
                if (reader.remaining < 4) break
                val panU = reader.readI16().toInt()
                val panV = reader.readI16().toInt()

                if (numVerts < 3 || (polyFlags and Ue1BspParser.PF_INVISIBLE) != 0u) continue

                val key = resolveUe1TextureKey(pkg, texRef).ifEmpty { "__untextured__" }
                val batch = batches.getOrPut(key) {
                    MutableBatch(
                        textureKey = key,
                        textureRef = texRef,
                        polyFlags = polyFlags,
                        masked = (polyFlags and Ue1BspParser.PF_MASKED) != 0u,
                        translucent = (polyFlags and Ue1BspParser.PF_TRANSLUCENT) != 0u,
                        twoSided = (polyFlags and Ue1BspParser.PF_TWO_SIDED) != 0u
                    )
                }

                val glN = normalize3(ueToGl(normal, 1f))
                val poly = FloatArray(numVerts * 8)
                for (k in 0 until numVerts) {
                    val pUe = ueVerts[k]
                    val pGl = ueToGl(pUe, worldScale)
                    val dx = pUe.x - base.x
                    val dy = pUe.y - base.y
                    val dz = pUe.z - base.z
                    val u = (dx * texU.x + dy * texU.y + dz * texU.z + panU) / 256f
                    val v = (dx * texV.x + dy * texV.y + dz * texV.z + panV) / 256f
                    minX = min(minX, pGl.x); minY = min(minY, pGl.y); minZ = min(minZ, pGl.z)
                    maxX = max(maxX, pGl.x); maxY = max(maxY, pGl.y); maxZ = max(maxZ, pGl.z)
                    val o = k * 8
                    poly[o] = pGl.x; poly[o + 1] = pGl.y; poly[o + 2] = pGl.z
                    poly[o + 3] = glN.x; poly[o + 4] = glN.y; poly[o + 5] = glN.z
                    poly[o + 6] = u; poly[o + 7] = v
                }

                for (k in 1 until numVerts - 1) {
                    val i0 = 0
                    val i1 = k * 8
                    val i2 = (k + 1) * 8
                    batch.addVertex(poly, i0)
                    batch.addVertex(poly, i1)
                    batch.addVertex(poly, i2)
                    totalTriangles++
                    totalVertices += 3
                }
                totalPolys++
            }
        }

        if (totalTriangles == 0) {
            return Ue1BspParser.BspParseResult(
                error = "UPolys exports were found, but produced 0 visible triangles."
            )
        }

        val center = Vec3f((minX + maxX) * 0.5f, (minY + maxY) * 0.5f, (minZ + maxZ) * 0.5f)
        val radius = max(1f, sqrt(
            (maxX - minX) * (maxX - minX) +
                (maxY - minY) * (maxY - minY) +
                (maxZ - minZ) * (maxZ - minZ)
        ) * 0.5f)

        return Ue1BspParser.BspParseResult(
            scene = BspScene(
                mapLabel = pkg.fileLabel,
                vectorCount = 0,
                pointCount = totalVertices,
                nodeCount = totalPolys,
                surfCount = batches.size,
                triangleCount = totalTriangles,
                boundsMin = Vec3f(minX, minY, minZ),
                boundsMax = Vec3f(maxX, maxY, maxZ),
                boundsCenter = center,
                boundsRadius = radius,
                batches = batches.values.map { it.freeze() },
                referencedPackages = emptyList(),
                polygonCount = totalPolys,
                vertexCount = totalVertices,
                formatLabel = XcmFormat.UE1_POLYS_BRUSH.label
            )
        )
    }

    private fun parseXcm1Standalone(
        rawBytes: ByteArray,
        mapLabel: String,
        worldScale: Float
    ): Ue1BspParser.BspParseResult {
        if (rawBytes.size < 48) {
            return Ue1BspParser.BspParseResult(error = "XCM1 file shorter than 48-byte header.")
        }

        val r = Ue1PackageParser.LittleEndianReader(rawBytes)
        val magic = r.readU32()
        if (magic != XCM1_MAGIC) {
            return Ue1BspParser.BspParseResult(error = "Invalid XCM1 magic.")
        }
        r.readU32() // version
        val flags = r.readU32()
        val materialCount = r.readU32().toLong()
        val vertexCount = r.readU32().toLong()
        val polygonCount = r.readU32().toLong()
        repeat(6) { r.readF32() } // header bounds min/max

        if (materialCount > 16_384L || vertexCount > 500_000L || polygonCount > 500_000L) {
            return Ue1BspParser.BspParseResult(error = "XCM1 table counts exceed safe parser bounds.")
        }

        val materials = ArrayList<Pair<String, UInt>>(materialCount.toInt())
        for (i in 0 until materialCount.toInt()) {
            if (r.remaining < 2) return Ue1BspParser.BspParseResult(error = "Truncated XCM1 material name length.")
            val nameLen = r.readU16()
            if (nameLen > 512 || nameLen > r.remaining) {
                return Ue1BspParser.BspParseResult(error = "Truncated XCM1 material name.")
            }
            val rawName = if (nameLen > 0) String(r.readBytes(nameLen), Charsets.UTF_8) else ""
            if (r.remaining < 16) return Ue1BspParser.BspParseResult(error = "Truncated XCM1 material metadata.")
            val polyFlags = r.readU32()
            r.readF32(); r.readF32(); r.readF32() // base color RGB
            materials += sanitizeMaterialKey(rawName) to polyFlags
        }

        val ueZUp = (flags and XCM_FLAG_UE_Z_UP) != 0u
        val verts = FloatArray(vertexCount.toInt() * 8)
        for (i in 0 until vertexCount.toInt()) {
            if (r.remaining < 32) return Ue1BspParser.BspParseResult(error = "Truncated XCM1 vertex table.")
            val rawPos = readVec3(r)
            val rawNorm = readVec3(r)
            val u = r.readF32()
            val v = r.readF32()
            val p = if (ueZUp) ueToGl(rawPos, worldScale) else rawPos
            val n = if (ueZUp) normalize3(ueToGl(rawNorm, 1f)) else rawNorm
            val o = i * 8
            verts[o] = p.x; verts[o + 1] = p.y; verts[o + 2] = p.z
            verts[o + 3] = n.x; verts[o + 4] = n.y; verts[o + 5] = n.z
            verts[o + 6] = u; verts[o + 7] = v
        }

        val batches = LinkedHashMap<String, MutableBatch>()
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE
        var visiblePolys = 0
        var totalTriangles = 0
        var emittedVerts = 0

        for (p in 0 until polygonCount.toInt()) {
            if (r.remaining < 10) return Ue1BspParser.BspParseResult(error = "Truncated XCM1 polygon header.")
            val matIdx = r.readU32().toInt()
            val polyFlags = r.readU32()
            val polyVertCount = r.readU16()
            if (polyVertCount > 256 || r.remaining < polyVertCount * 4) {
                return Ue1BspParser.BspParseResult(error = "Truncated or invalid XCM1 polygon index buffer.")
            }
            val indices = IntArray(polyVertCount) { r.readI32() }
            if (polyVertCount < 3) continue

            val matDef = materials.getOrNull(matIdx)
            val matKey = matDef?.first ?: "__untextured__"
            val combinedFlags = polyFlags or (matDef?.second ?: 0u)
            if ((combinedFlags and Ue1BspParser.PF_INVISIBLE) != 0u) continue

            if (indices.any { it < 0 || it >= vertexCount.toInt() }) continue

            val batch = batches.getOrPut(matKey) {
                MutableBatch(
                    textureKey = matKey,
                    textureRef = matIdx + 1,
                    polyFlags = combinedFlags,
                    masked = (combinedFlags and Ue1BspParser.PF_MASKED) != 0u,
                    translucent = (combinedFlags and Ue1BspParser.PF_TRANSLUCENT) != 0u,
                    twoSided = (combinedFlags and Ue1BspParser.PF_TWO_SIDED) != 0u
                )
            }

            val v0 = indices[0] * 8
            val v1 = indices[1] * 8
            val v2 = indices[2] * 8
            val faceN = normalize3(
                cross3(
                    Vec3f(verts[v1] - verts[v0], verts[v1 + 1] - verts[v0 + 1], verts[v1 + 2] - verts[v0 + 2]),
                    Vec3f(verts[v2] - verts[v0], verts[v2 + 1] - verts[v0 + 1], verts[v2 + 2] - verts[v0 + 2])
                )
            )

            for (k in 1 until polyVertCount - 1) {
                val tri = intArrayOf(indices[0], indices[k], indices[k + 1])
                for (vi in tri) {
                    val o = vi * 8
                    val px = verts[o]; val py = verts[o + 1]; val pz = verts[o + 2]
                    var nx = verts[o + 3]; var ny = verts[o + 4]; var nz = verts[o + 5]
                    if (nx * nx + ny * ny + nz * nz < 1e-6f) {
                        nx = faceN.x; ny = faceN.y; nz = faceN.z
                    }
                    minX = min(minX, px); minY = min(minY, py); minZ = min(minZ, pz)
                    maxX = max(maxX, px); maxY = max(maxY, py); maxZ = max(maxZ, pz)
                    batch.addVertex(px, py, pz, nx, ny, nz, verts[o + 6], verts[o + 7])
                    emittedVerts++
                }
                totalTriangles++
            }
            visiblePolys++
        }

        if (totalTriangles == 0) {
            return Ue1BspParser.BspParseResult(error = "XCM1 file parsed cleanly, but produced 0 visible triangles.")
        }

        val center = Vec3f((minX + maxX) * 0.5f, (minY + maxY) * 0.5f, (minZ + maxZ) * 0.5f)
        val radius = max(1f, sqrt(
            (maxX - minX) * (maxX - minX) +
                (maxY - minY) * (maxY - minY) +
                (maxZ - minZ) * (maxZ - minZ)
        ) * 0.5f)

        return Ue1BspParser.BspParseResult(
            scene = BspScene(
                mapLabel = mapLabel,
                vectorCount = 0,
                pointCount = vertexCount.toInt(),
                nodeCount = visiblePolys,
                surfCount = batches.size,
                triangleCount = totalTriangles,
                boundsMin = Vec3f(minX, minY, minZ),
                boundsMax = Vec3f(maxX, maxY, maxZ),
                boundsCenter = center,
                boundsRadius = radius,
                batches = batches.values.map { it.freeze() },
                referencedPackages = emptyList(),
                polygonCount = visiblePolys,
                vertexCount = emittedVerts,
                formatLabel = XcmFormat.XCM_STANDALONE_BSP.label
            )
        )
    }

    private fun resolveUe1TextureKey(pkg: Ue1PackageReport, texRef: Int): String {
        if (texRef == 0) return ""
        if (texRef > 0) {
            return pkg.exports.getOrNull(texRef - 1)?.objectName?.let {
                "local.${it.lowercase(Locale.ROOT)}"
            } ?: ""
        }
        val imp = pkg.imports.getOrNull(-texRef - 1) ?: return ""
        var pkgName = ""
        var outer = imp.packageRef
        var guard = 0
        while (outer < 0 && guard++ < 8) {
            val oImp = pkg.imports.getOrNull(-outer - 1) ?: break
            if (oImp.packageRef == 0 || oImp.className == "Package") {
                pkgName = oImp.objectName
                if (oImp.packageRef == 0) break
            }
            outer = oImp.packageRef
        }
        return if (pkgName.isNotEmpty()) {
            "${pkgName.lowercase(Locale.ROOT)}.${imp.objectName.lowercase(Locale.ROOT)}"
        } else {
            imp.objectName.lowercase(Locale.ROOT)
        }
    }

    private fun collectReferencedPackages(scene: BspScene): List<String> {
        val out = LinkedHashSet<String>()
        for (batch in scene.batches) {
            val dot = batch.textureKey.indexOf('.')
            if (dot > 0) {
                val prefix = batch.textureKey.substring(0, dot)
                if (prefix != "local" && prefix != "__untextured__") {
                    out += prefix
                }
            }
        }
        return out.toList()
    }

    private fun sanitizeMaterialKey(raw: String): String {
        if (raw.isBlank()) return "__untextured__"
        var s = raw.lowercase(Locale.ROOT).replace('\\', '/').replace(':', '.')
        if (s.startsWith("textures/")) s = s.removePrefix("textures/")
        s = s.replace(".utx.", ".")
        return s.ifBlank { "__untextured__" }
    }

    private fun readVec3(r: Ue1PackageParser.LittleEndianReader): Vec3f =
        Vec3f(r.readF32(), r.readF32(), r.readF32())

    private fun ueToGl(v: Vec3f, scale: Float): Vec3f = Vec3f(v.y * scale, v.z * scale, -v.x * scale)

    private fun cross3(a: Vec3f, b: Vec3f): Vec3f = Vec3f(
        a.y * b.z - a.z * b.y,
        a.z * b.x - a.x * b.z,
        a.x * b.y - a.y * b.x
    )

    private fun normalize3(v: Vec3f): Vec3f {
        val len = sqrt(v.x * v.x + v.y * v.y + v.z * v.z)
        return if (len < 1e-6f) Vec3f(0f, 1f, 0f) else Vec3f(v.x / len, v.y / len, v.z / len)
    }

    private fun hexPreview(bytes: ByteArray, maxBytes: Int): String =
        bytes.take(maxBytes).joinToString(" ") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }

    private class MutableBatch(
        val textureKey: String,
        val textureRef: Int,
        val polyFlags: UInt,
        val masked: Boolean,
        val translucent: Boolean,
        val twoSided: Boolean,
        var data: FloatArray = FloatArray(192),
        var size: Int = 0
    ) {
        fun addVertex(src: FloatArray, offset: Int) {
            addVertex(
                src[offset], src[offset + 1], src[offset + 2],
                src[offset + 3], src[offset + 4], src[offset + 5],
                src[offset + 6], src[offset + 7]
            )
        }

        fun addVertex(x: Float, y: Float, z: Float, nx: Float, ny: Float, nz: Float, u: Float, v: Float) {
            if (size + 8 > data.size) {
                data = data.copyOf(data.size * 2)
            }
            data[size++] = x
            data[size++] = y
            data[size++] = z
            data[size++] = nx
            data[size++] = ny
            data[size++] = nz
            data[size++] = u
            data[size++] = v
        }

        fun freeze(): BspMaterialBatch = BspMaterialBatch(
            textureKey = textureKey,
            textureRef = textureRef,
            polyFlags = polyFlags,
            masked = masked,
            translucent = translucent,
            twoSided = twoSided,
            interleavedVertices = data.copyOf(size)
        )
    }
}
