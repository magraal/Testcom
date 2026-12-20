package com.example.engine

import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * UE1 v69 UModel BSP geometry extractor.
 * Mirrors app/src/main/cpp/engine/ue1/ue1_bsp.cpp so live preview and unit tests
 * parse real .unr maps identically to the native C++20 runtime.
 */
object Ue1BspParser {

    private const val RF_HAS_STACK = 0x02000000u
    internal const val PF_INVISIBLE = 0x00000001u
    internal const val PF_MASKED = 0x00000002u
    internal const val PF_TRANSLUCENT = 0x00000004u
    internal const val PF_TWO_SIDED = 0x00000100u

    internal data class TaggedProperty(
        val name: String,
        val type: Int,
        val boolValue: Boolean,
        val structName: String,
        val payload: ByteArray
    )

    data class BspParseResult(
        val scene: BspScene? = null,
        val error: String = ""
    ) {
        val ok: Boolean get() = scene != null
    }

    private fun resolveName(pkg: Ue1PackageReport, idx: Int): String =
        if (idx in pkg.names.indices) pkg.names[idx].name else "Name#$idx"

    private fun readArrayIndex(reader: Ue1PackageParser.LittleEndianReader): Int? {
        if (reader.remaining < 1) return null
        val b0 = reader.readU8()
        if ((b0 and 0x80) == 0) return b0
        if (reader.remaining < 1) return null
        val b1 = reader.readU8()
        if ((b0 and 0x40) == 0) return ((b0 and 0x3F) shl 8) or b1
        if (reader.remaining < 2) return null
        val b2 = reader.readU8()
        val b3 = reader.readU8()
        return ((b0 and 0x3F) shl 24) or (b1 shl 16) or (b2 shl 8) or b3
    }

    internal fun parseTaggedProperties(
        reader: Ue1PackageParser.LittleEndianReader,
        pkg: Ue1PackageReport
    ): Map<String, TaggedProperty>? {
        val out = LinkedHashMap<String, TaggedProperty>()
        for (iter in 0 until 4096) {
            val nameIdx = reader.readCompactIndex() ?: return null
            if (nameIdx !in pkg.names.indices) return null
            val propName = pkg.names[nameIdx].name
            if (propName == "None") return out

            if (reader.remaining < 1) return null
            val info = reader.readU8()
            val type = info and 0x0F
            val sizeType = (info shr 4) and 0x07
            val arrayFlag = (info and 0x80) != 0

            val structName = if (type == 10) {
                val structIdx = reader.readCompactIndex() ?: return null
                if (structIdx !in pkg.names.indices) return null
                pkg.names[structIdx].name
            } else {
                ""
            }

            val propSize = when (sizeType) {
                0 -> 1
                1 -> 2
                2 -> 4
                3 -> 12
                4 -> 16
                5 -> {
                    if (reader.remaining < 1) return null
                    reader.readU8()
                }
                6 -> {
                    if (reader.remaining < 2) return null
                    reader.readU16()
                }
                7 -> {
                    if (reader.remaining < 4) return null
                    reader.readI32()
                }
                else -> 0
            }
            if (propSize < 0) return null

            if (arrayFlag && type != 3) {
                readArrayIndex(reader) ?: return null
            }

            val boolVal: Boolean
            val payload: ByteArray
            if (type == 3) {
                boolVal = arrayFlag
                payload = ByteArray(0)
            } else {
                boolVal = false
                if (propSize > reader.remaining) return null
                payload = if (propSize > 0) reader.readBytes(propSize) else ByteArray(0)
            }

            out[propName.lowercase(Locale.ROOT)] = TaggedProperty(
                name = propName,
                type = type,
                boolValue = boolVal,
                structName = structName,
                payload = payload
            )
        }
        return null
    }

    private fun resolveTextureKey(pkg: Ue1PackageReport, texRef: Int): String {
        if (texRef == 0) return ""
        if (texRef > 0) {
            val idx = texRef - 1
            return pkg.exports.getOrNull(idx)?.objectName?.let {
                "local.${it.lowercase(Locale.ROOT)}"
            } ?: ""
        }
        val idx = -texRef - 1
        val imp = pkg.imports.getOrNull(idx) ?: return ""
        var pkgName = ""
        var outer = imp.packageRef
        var guard = 0
        while (outer < 0 && guard++ < 8) {
            val oIdx = -outer - 1
            val oImp = pkg.imports.getOrNull(oIdx) ?: break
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

    private fun dot3(a: Vec3f, b: Vec3f): Float = a.x * b.x + a.y * b.y + a.z * b.z

    // UE1: LH Z-up (X fwd, Y right, Z up) -> GL: RH Y-up (X right, Y up, -Z fwd)
    private fun ueToGl(v: Vec3f, scale: Float): Vec3f = Vec3f(v.y * scale, v.z * scale, -v.x * scale)

    private fun normalize3(v: Vec3f): Vec3f {
        val len = sqrt(v.x * v.x + v.y * v.y + v.z * v.z)
        return if (len < 1e-6f) Vec3f(0f, 1f, 0f) else Vec3f(v.x / len, v.y / len, v.z / len)
    }

    private class RawNode(
        val iVertPool: Int,
        val iSurf: Int,
        val numVertices: Int
    )

    private class RawSurf(
        val textureRef: Int,
        val polyFlags: UInt,
        val pBase: Int,
        val vNormal: Int,
        val vTextureU: Int,
        val vTextureV: Int,
        val panU: Int,
        val panV: Int
    )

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

    fun extractBspScene(
        rawBytes: ByteArray,
        pkg: Ue1PackageReport,
        worldScale: Float = 1f / 64f
    ): BspParseResult {
        val modelExport = pkg.exports
            .filter { it.classLabel == "Model" && it.serialSize > 0 && it.serialOffset >= 0 }
            .let { models ->
                models.firstOrNull { it.objectName == "MyLevel" }
                    ?: models.maxByOrNull { it.serialSize }
            } ?: return BspParseResult(error = "No UModel BSP export found in package.")

        val start = modelExport.serialOffset
        val end = start + modelExport.serialSize
        if (start < 0 || start >= rawBytes.size || end > rawBytes.size) {
            return BspParseResult(error = "UModel export slice exceeds file size.")
        }

        val reader = Ue1PackageParser.LittleEndianReader(rawBytes.copyOfRange(start, end))

        if ((modelExport.objectFlags and RF_HAS_STACK) != 0u) {
            val node = reader.readCompactIndex() ?: return BspParseResult(error = "Truncated state node.")
            reader.readCompactIndex() ?: return BspParseResult(error = "Truncated stateFrame.")
            if (reader.remaining < 12) return BspParseResult(error = "Truncated state probe/latent.")
            reader.readU32()
            reader.readU32()
            reader.readI32()
            if (node != 0) reader.readCompactIndex() ?: return BspParseResult(error = "Truncated state offset.")
        }

        parseTaggedProperties(reader, pkg)
            ?: return BspParseResult(error = "Failed to parse UModel tagged properties.")

        // UPrimitive bounding box (25 bytes) + bounding sphere (16 bytes)
        if (reader.remaining < 41) {
            return BspParseResult(error = "Truncated UPrimitive bounds inside UModel.")
        }
        repeat(6) { reader.readF32() } // box min/max
        reader.readU8()                // box valid
        repeat(4) { reader.readF32() } // sphere

        // Vectors
        val vecCount = reader.readCompactIndex()
        if (vecCount == null || vecCount < 0 || vecCount > 200_000 || reader.remaining < vecCount * 12) {
            return BspParseResult(error = "Invalid or truncated UModel Vectors array.")
        }
        val vectors = Array(vecCount) { Vec3f(reader.readF32(), reader.readF32(), reader.readF32()) }

        // Points
        val ptCount = reader.readCompactIndex()
        if (ptCount == null || ptCount < 0 || ptCount > 200_000 || reader.remaining < ptCount * 12) {
            return BspParseResult(error = "Invalid or truncated UModel Points array.")
        }
        val points = Array(ptCount) { Vec3f(reader.readF32(), reader.readF32(), reader.readF32()) }

        // Nodes (FBspNode)
        val nodeCount = reader.readCompactIndex()
        if (nodeCount == null || nodeCount < 0 || nodeCount > 200_000) {
            return BspParseResult(error = "Invalid UModel Nodes count.")
        }
        val nodes = ArrayList<RawNode>(nodeCount)
        for (i in 0 until nodeCount) {
            if (reader.remaining < 25) return BspParseResult(error = "Truncated FBspNode at $i.")
            repeat(4) { reader.readF32() } // Plane
            reader.readU32()               // ZoneMask lo
            reader.readU32()               // ZoneMask hi
            reader.readU8()                // NodeFlags
            val iVertPool = reader.readCompactIndex() ?: return BspParseResult(error = "Truncated iVertPool.")
            val iSurf = reader.readCompactIndex() ?: return BspParseResult(error = "Truncated iSurf.")
            reader.readCompactIndex() ?: return BspParseResult(error = "Truncated iBack.")
            reader.readCompactIndex() ?: return BspParseResult(error = "Truncated iFront.")
            reader.readCompactIndex() ?: return BspParseResult(error = "Truncated iPlane.")
            reader.readCompactIndex() ?: return BspParseResult(error = "Truncated iCollisionBound.")
            reader.readCompactIndex() ?: return BspParseResult(error = "Truncated iRenderBound.")
            if (reader.remaining < 11) return BspParseResult(error = "Truncated FBspNode tail at $i.")
            reader.readU8() // iZone[0]
            reader.readU8() // iZone[1]
            val numVerts = reader.readU8()
            reader.readI32() // iLeaf[0]
            reader.readI32() // iLeaf[1]
            nodes += RawNode(iVertPool, iSurf, numVerts)
        }

        // Surfs (FBspSurf)
        val surfCount = reader.readCompactIndex()
        if (surfCount == null || surfCount < 0 || surfCount > 100_000) {
            return BspParseResult(error = "Invalid UModel Surfs count.")
        }
        val surfs = ArrayList<RawSurf>(surfCount)
        for (i in 0 until surfCount) {
            val texRef = reader.readCompactIndex() ?: return BspParseResult(error = "Truncated surf textureRef.")
            if (reader.remaining < 4) return BspParseResult(error = "Truncated surf polyFlags.")
            val polyFlags = reader.readU32()
            val pBase = reader.readCompactIndex() ?: return BspParseResult(error = "Truncated surf pBase.")
            val vNormal = reader.readCompactIndex() ?: return BspParseResult(error = "Truncated surf vNormal.")
            val vTexU = reader.readCompactIndex() ?: return BspParseResult(error = "Truncated surf vTextureU.")
            val vTexV = reader.readCompactIndex() ?: return BspParseResult(error = "Truncated surf vTextureV.")
            reader.readCompactIndex() ?: return BspParseResult(error = "Truncated surf iLightMap.")
            reader.readCompactIndex() ?: return BspParseResult(error = "Truncated surf iBrushPoly.")
            if (reader.remaining < 4) return BspParseResult(error = "Truncated surf pan.")
            val panU = reader.readI16().toInt()
            val panV = reader.readI16().toInt()
            reader.readCompactIndex() ?: return BspParseResult(error = "Truncated surf actorRef.")
            surfs += RawSurf(texRef, polyFlags, pBase, vNormal, vTexU, vTexV, panU, panV)
        }

        // Verts (FVert)
        val vertCount = reader.readCompactIndex()
        if (vertCount == null || vertCount < 0 || vertCount > 500_000) {
            return BspParseResult(error = "Invalid UModel Verts count.")
        }
        val vertPoints = IntArray(vertCount)
        for (i in 0 until vertCount) {
            val vp = reader.readCompactIndex() ?: return BspParseResult(error = "Truncated FVert pVertex.")
            reader.readCompactIndex() ?: return BspParseResult(error = "Truncated FVert iSide.")
            vertPoints[i] = vp
        }

        val batchMap = LinkedHashMap<String, MutableBatch>()
        val extPackages = LinkedHashSet<String>()
        var triangleCount = 0
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE

        for (node in nodes) {
            if (node.numVertices < 3 || node.iSurf !in surfs.indices) continue
            val surf = surfs[node.iSurf]
            if ((surf.polyFlags and PF_INVISIBLE) != 0u) continue
            if (node.iVertPool < 0 || node.iVertPool + node.numVertices > vertPoints.size) continue

            val base = points.getOrElse(surf.pBase) { Vec3f() }
            val rawN = vectors.getOrElse(surf.vNormal) { Vec3f(0f, 0f, 1f) }
            val texU = vectors.getOrElse(surf.vTextureU) { Vec3f(1f, 0f, 0f) }
            val texV = vectors.getOrElse(surf.vTextureV) { Vec3f(0f, 1f, 0f) }
            val glN = normalize3(ueToGl(rawN, 1f))

            val key = resolveTextureKey(pkg, surf.textureRef)
            val batchKey = key.ifEmpty { "__untextured__" }
            val dotIdx = batchKey.indexOf('.')
            if (dotIdx > 0) {
                val prefix = batchKey.substring(0, dotIdx)
                if (prefix != "local" && prefix.isNotEmpty()) {
                    extPackages += prefix
                }
            }

            val batch = batchMap.getOrPut(batchKey) {
                MutableBatch(
                    textureKey = batchKey,
                    textureRef = surf.textureRef,
                    polyFlags = surf.polyFlags,
                    masked = (surf.polyFlags and PF_MASKED) != 0u,
                    translucent = (surf.polyFlags and PF_TRANSLUCENT) != 0u,
                    twoSided = (surf.polyFlags and PF_TWO_SIDED) != 0u
                )
            }

            val poly = FloatArray(node.numVertices * 8)
            var polyOk = true
            for (k in 0 until node.numVertices) {
                val ptIdx = vertPoints[node.iVertPool + k]
                if (ptIdx !in points.indices) {
                    polyOk = false
                    break
                }
                val pUe = points[ptIdx]
                val pGl = ueToGl(pUe, worldScale)
                val delta = Vec3f(pUe.x - base.x, pUe.y - base.y, pUe.z - base.z)

                // Normalize UV against 256px reference; renderer rescales by 256/actualWidth when bound.
                val u = (dot3(delta, texU) + surf.panU) / 256f
                val v = (dot3(delta, texV) + surf.panV) / 256f

                minX = min(minX, pGl.x)
                minY = min(minY, pGl.y)
                minZ = min(minZ, pGl.z)
                maxX = max(maxX, pGl.x)
                maxY = max(maxY, pGl.y)
                maxZ = max(maxZ, pGl.z)

                val o = k * 8
                poly[o] = pGl.x
                poly[o + 1] = pGl.y
                poly[o + 2] = pGl.z
                poly[o + 3] = glN.x
                poly[o + 4] = glN.y
                poly[o + 5] = glN.z
                poly[o + 6] = u
                poly[o + 7] = v
            }
            if (!polyOk) continue

            // Fan triangulation matching UE1 convex BSP polygons
            for (k in 1 until node.numVertices - 1) {
                val i0 = 0
                val i1 = k * 8
                val i2 = (k + 1) * 8
                batch.addVertex(
                    poly[i0], poly[i0 + 1], poly[i0 + 2],
                    poly[i0 + 3], poly[i0 + 4], poly[i0 + 5],
                    poly[i0 + 6], poly[i0 + 7]
                )
                batch.addVertex(
                    poly[i1], poly[i1 + 1], poly[i1 + 2],
                    poly[i1 + 3], poly[i1 + 4], poly[i1 + 5],
                    poly[i1 + 6], poly[i1 + 7]
                )
                batch.addVertex(
                    poly[i2], poly[i2 + 1], poly[i2 + 2],
                    poly[i2 + 3], poly[i2 + 4], poly[i2 + 5],
                    poly[i2 + 6], poly[i2 + 7]
                )
                triangleCount++
            }
        }

        if (triangleCount == 0) {
            return BspParseResult(error = "UModel parsed cleanly, but produced 0 visible triangles.")
        }

        val center = Vec3f((minX + maxX) * 0.5f, (minY + maxY) * 0.5f, (minZ + maxZ) * 0.5f)
        val dx = maxX - minX
        val dy = maxY - minY
        val dz = maxZ - minZ
        val radius = max(1f, sqrt(dx * dx + dy * dy + dz * dz) * 0.5f)

        return BspParseResult(
            scene = BspScene(
                mapLabel = pkg.fileLabel,
                vectorCount = vectors.size,
                pointCount = points.size,
                nodeCount = nodes.size,
                surfCount = surfs.size,
                triangleCount = triangleCount,
                boundsMin = Vec3f(minX, minY, minZ),
                boundsMax = Vec3f(maxX, maxY, maxZ),
                boundsCenter = center,
                boundsRadius = radius,
                batches = batchMap.values.map { it.freeze() },
                referencedPackages = extPackages.toList()
            )
        )
    }
}
