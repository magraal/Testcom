package com.example.engine

import android.content.Context
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Direct binary parser for X-COM: Enforcer .xcm (and .unr) map packages.
 * Mirrors app/src/main/cpp/engine/ue1/xcm_bsp_parser.cpp:
 *  1. Multi-profile UE1 v69 UModel BSP decoder (Standard, TTransArray Owner, Leaf16,
 *     TTrans + Leaf16, Int32 Refs, No RenderBound).
 *  2. UE1 v69 UPolys brush polygon fallback (with/without TTransArray Owner prefix).
 *  3. Standalone XCM1 binary BSP container (magic "XCM1" / 0x314D4358).
 *  4. Post-property hex diagnostics when an unknown UE1 variant is encountered.
 */
object XcmBspParser {

    const val XCM1_MAGIC: UInt = 0x314D4358u // "XCM1" little-endian
    const val XCM_FLAG_UE_Z_UP: UInt = 0x00000001u
    private const val RF_HAS_STACK = 0x02000000u
    internal const val PF_MODULATED = 0x00000040u
    internal const val PF_UNLIT = 0x00400000u

    private enum class TransOwnerMode { NONE, PREFIX, SUFFIX }

    private data class XcmModelProfile(
        val name: String,
        val transOwnerMode: TransOwnerMode = TransOwnerMode.NONE,
        val leafI16: Boolean = false,
        val int32Indices: Boolean = false,
        val hasSurfActor: Boolean = true,
        val omitRenderBound: Boolean = false
    )

    private val PROFILES = listOf(
        XcmModelProfile(name = "UE1 v69 (Standard)"),
        XcmModelProfile(name = "UE1 v69 (TTrans Suffix)", transOwnerMode = TransOwnerMode.SUFFIX),
        XcmModelProfile(name = "UE1 v69 (TTrans Suffix+Leaf16)", transOwnerMode = TransOwnerMode.SUFFIX, leafI16 = true),
        XcmModelProfile(name = "UE1 v69 (TTrans Owner)", transOwnerMode = TransOwnerMode.PREFIX),
        XcmModelProfile(name = "UE1 v69 (Leaf16)", leafI16 = true),
        XcmModelProfile(name = "UE1 v69 (TTrans + Leaf16)", transOwnerMode = TransOwnerMode.PREFIX, leafI16 = true),
        XcmModelProfile(name = "UE1 v69 (Int32 Refs)", int32Indices = true),
        XcmModelProfile(name = "UE1 v69 (TTrans Suffix+Int32)", transOwnerMode = TransOwnerMode.SUFFIX, int32Indices = true),
        XcmModelProfile(name = "UE1 v69 (No RenderBound)", omitRenderBound = true),
        XcmModelProfile(name = "UE1 v69 (No Surf Actor)", hasSurfActor = false),
        XcmModelProfile(name = "UE1 v69 (TTrans Suffix+NoAct)", transOwnerMode = TransOwnerMode.SUFFIX, hasSurfActor = false)
    )

    private data class RawNode(
        val iVertPool: Int,
        val iSurf: Int,
        val numVertices: Int
    )

    private data class RawSurf(
        val textureRef: Int,
        val polyFlags: UInt,
        val pBase: Int,
        val vNormal: Int,
        val vTextureU: Int,
        val vTextureV: Int,
        val panU: Int,
        val panV: Int
    )

    private data class ProfileAttempt(
        val scene: BspScene? = null,
        val score: Double = -1.0,
        val error: String = ""
    )

    private data class MultiProfileResult(
        val scene: BspScene? = null,
        val profileName: String = "",
        val diagnostics: String = "",
        val error: String = ""
    ) {
        val ok: Boolean get() = scene != null
    }

    data class XcmParseResult(
        val format: XcmFormat = XcmFormat.UNKNOWN,
        val scene: BspScene? = null,
        val packageReport: Ue1PackageReport? = null,
        val referencedPackages: List<String> = emptyList(),
        val diagnosticHex: String = "",
        val error: String = "",
        val profileName: String = "",
        val diagnostics: String = ""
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
            // Parse full package tables directly so large maps (00-40) are never capped by the 512-entry JSON preview limit.
            val pkg = Ue1PackageParser.parseBytes(bytes, mapLabel)
            if (!pkg.valid) {
                return XcmParseResult(
                    format = fmt,
                    packageReport = pkg,
                    diagnosticHex = diagHex,
                    error = "Invalid UE1 .xcm package: ${pkg.error}"
                )
            }

            // 1. Multi-profile direct UE1 UModel BSP decoder
            val bspRes = extractUModelMultiProfile(bytes, pkg, worldScale)
            if (bspRes.ok && bspRes.scene != null) {
                return XcmParseResult(
                    format = XcmFormat.UE1_PACKAGE_BSP,
                    scene = bspRes.scene,
                    packageReport = pkg,
                    referencedPackages = collectReferencedPackages(bspRes.scene),
                    diagnosticHex = diagHex,
                    profileName = bspRes.profileName,
                    diagnostics = bspRes.diagnostics
                )
            }

            // 2. Fallback: UPolys brush polygon export (tries with & without TTransArray Owner)
            val polysRes = extractUe1Polys(bytes, pkg, worldScale)
            if (polysRes.ok && polysRes.scene != null) {
                return XcmParseResult(
                    format = XcmFormat.UE1_POLYS_BRUSH,
                    scene = polysRes.scene,
                    packageReport = pkg,
                    referencedPackages = collectReferencedPackages(polysRes.scene),
                    diagnosticHex = diagHex,
                    profileName = polysRes.scene.formatLabel
                )
            }

            return XcmParseResult(
                format = fmt,
                packageReport = pkg,
                diagnosticHex = diagHex,
                diagnostics = bspRes.diagnostics,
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
                    diagnosticHex = diagHex,
                    profileName = XcmFormat.XCM_STANDALONE_BSP.label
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
        val byKey = LinkedHashMap<String, Ue1DecodedTexture>()
        result.packageReport?.let { pkg ->
            if (pkg.valid) {
                for (tex in Ue1TextureDecoder.decodeAllP8Textures(mapBytes, pkg, "local")) {
                    byKey.putIfAbsent(tex.key, tex)
                }
            }
        }
        val visitedPkgs = HashSet<String>()
        for (rawPkgName in result.referencedPackages) {
            val pkgName = rawPkgName.trim().lowercase(Locale.ROOT)
            if (pkgName.isEmpty() || pkgName == "local" || !visitedPkgs.add(pkgName)) continue
            val pkgEntry = vfs.resolve("Textures/$pkgName.utx")
                ?: vfs.resolve("$pkgName.utx")
                ?: vfs.resolve("System/$pkgName.u")
                ?: vfs.resolve("$pkgName.u")
                ?: vfs.resolve("Maps/$pkgName.xcm")
                ?: vfs.resolve("Maps/$pkgName.unr")
                ?: continue
            runCatching {
                val pkgBytes = vfs.readEntryBytes(context, pkgEntry)
                val pkgReport = Ue1PackageParser.parseBytes(pkgBytes, pkgEntry.virtualPath)
                if (pkgReport.valid) {
                    val decoded = Ue1TextureDecoder.decodeAllP8Textures(
                        rawBytes = pkgBytes,
                        pkg = pkgReport,
                        packagePrefix = pkgName
                    )
                    for (tex in decoded) {
                        byKey.putIfAbsent(tex.key, tex)
                    }
                }
            }
        }
        return byKey.values.toList()
    }

    private fun findCandidateModelExports(pkg: Ue1PackageReport): List<Ue1ExportEntry> =
        pkg.exports
            .filter { exp ->
                exp.serialSize > 0 && exp.serialOffset >= 0 && run {
                    val cls = exp.classLabel.lowercase(Locale.ROOT)
                    val name = exp.objectName.lowercase(Locale.ROOT)
                    cls == "model" || name == "mylevel" || name == "levelmodel"
                }
            }
            .sortedWith(
                compareByDescending<Ue1ExportEntry> { it.objectName.equals("MyLevel", ignoreCase = true) }
                    .thenByDescending { it.serialSize }
            )

    private fun extractUModelMultiProfile(
        rawBytes: ByteArray,
        pkg: Ue1PackageReport,
        worldScale: Float
    ): MultiProfileResult {
        val candidates = findCandidateModelExports(pkg)
        if (candidates.isEmpty()) {
            return MultiProfileResult(error = "No UModel BSP export found in .xcm package.")
        }

        var bestScene: BspScene? = null
        var bestProfile = ""
        var bestScore = -1.0
        val diag = StringBuilder()

        for (exp in candidates) {
            val start = exp.serialOffset
            val end = start + exp.serialSize
            if (start < 0 || start >= rawBytes.size || end > rawBytes.size) {
                diag.append("export '${exp.objectName}' out of bounds; ")
                continue
            }
            val slice = rawBytes.copyOfRange(start, end)

            for (profile in PROFILES) {
                val attempt = tryDecodeUModelProfile(slice, pkg, exp, profile, worldScale)
                if (attempt.scene != null && attempt.score > bestScore) {
                    bestScore = attempt.score
                    bestScene = attempt.scene
                    bestProfile = profile.name
                } else if (attempt.scene == null) {
                    diag.append("[${profile.name}: ${attempt.error}] ")
                }
            }

            if (bestScene != null && bestScore >= 95.0 && exp.objectName.equals("MyLevel", ignoreCase = true)) {
                return MultiProfileResult(
                    scene = bestScene,
                    profileName = bestProfile,
                    diagnostics = bestScene.parseDiagnostics
                )
            }

            if (bestScene == null) {
                // Append raw post-property hex diagnostic for reverse engineering custom UE1 builds
                val probe = Ue1PackageParser.LittleEndianReader(slice)
                skipHasStack(probe, exp.objectFlags)
                val propsOk = Ue1BspParser.parseTaggedProperties(probe, pkg) != null
                val afterProps = (slice.size - probe.remaining).coerceIn(0, slice.size)
                val tailHex = hexPreview(slice.copyOfRange(afterProps, slice.size), 32)
                diag.append(
                    "ver=${pkg.packageVersion} lic=${pkg.licenseeVersion} " +
                        "tables(n=${pkg.names.size},i=${pkg.imports.size},e=${pkg.exports.size}) " +
                        "Export='${exp.objectName}' class='${exp.classLabel}' " +
                        "off=${exp.serialOffset} sz=${exp.serialSize} " +
                        "propsOk=$propsOk hex@$afterProps=$tailHex; "
                )
            }
        }

        if (bestScene != null && bestScore > 0.0) {
            return MultiProfileResult(
                scene = bestScene,
                profileName = bestProfile,
                diagnostics = bestScene.parseDiagnostics
            )
        }

        val diagText = diag.toString()
        return MultiProfileResult(
            diagnostics = diagText,
            error = "All UModel binary profiles failed on .xcm export. $diagText"
        )
    }

    private fun tryDecodeUModelProfile(
        exportSlice: ByteArray,
        pkg: Ue1PackageReport,
        exp: Ue1ExportEntry,
        profile: XcmModelProfile,
        worldScale: Float
    ): ProfileAttempt {
        val reader = Ue1PackageParser.LittleEndianReader(exportSlice)
        if (!skipHasStack(reader, exp.objectFlags)) {
            return ProfileAttempt(error = "truncated RF_HasStack")
        }

        if (Ue1BspParser.parseTaggedProperties(reader, pkg) == null) {
            return ProfileAttempt(error = "tagged properties failed")
        }

        // UPrimitive bounding box (25 B) + bounding sphere (16 B)
        if (reader.remaining < 41) {
            return ProfileAttempt(error = "truncated UPrimitive bounds")
        }
        val boxMin = readVec3(reader)
        val boxMax = readVec3(reader)
        reader.readU8() // boxIsValid
        reader.readF32(); reader.readF32(); reader.readF32()
        val sphR = reader.readF32()
        if (!isFiniteVec3(boxMin) || !isFiniteVec3(boxMax) || !sphR.isFinite()) {
            return ProfileAttempt(error = "non-finite UPrimitive bounds")
        }

        // Vectors (FVector[])
        val vecCount = readArrayCount(reader, profile.transOwnerMode, 250_000)
            ?: return ProfileAttempt(error = "invalid Vectors count")
        if (vecCount.toLong() * 12L > reader.remaining.toLong()) {
            return ProfileAttempt(error = "truncated Vectors")
        }
        val vectors = Array(vecCount) {
            val v = readVec3(reader)
            if (!isFiniteVec3(v)) return ProfileAttempt(error = "non-finite Vectors")
            v
        }
        if (!skipArrayOwnerSuffix(reader, profile.transOwnerMode)) {
            return ProfileAttempt(error = "truncated Vectors owner suffix")
        }

        // Points (FVector[])
        val ptCount = readArrayCount(reader, profile.transOwnerMode, 250_000)
            ?: return ProfileAttempt(error = "invalid Points count")
        if (ptCount.toLong() * 12L > reader.remaining.toLong()) {
            return ProfileAttempt(error = "truncated Points")
        }
        val points = Array(ptCount) {
            val p = readVec3(reader)
            if (!isFiniteVec3(p)) return ProfileAttempt(error = "non-finite Points")
            p
        }
        if (!skipArrayOwnerSuffix(reader, profile.transOwnerMode)) {
            return ProfileAttempt(error = "truncated Points owner suffix")
        }

        // Nodes (FBspNode[])
        val nodeCount = readArrayCount(reader, profile.transOwnerMode, 250_000)
            ?: return ProfileAttempt(error = "invalid Nodes count")
        val nodes = ArrayList<RawNode>(min(nodeCount, 65_536))
        for (i in 0 until nodeCount) {
            if (reader.remaining < 25) return ProfileAttempt(error = "truncated FBspNode")
            reader.readF32(); reader.readF32(); reader.readF32(); reader.readF32() // Plane
            reader.readU32(); reader.readU32() // ZoneMask
            reader.readU8() // NodeFlags
            val iVertPool = readIndex(reader, profile.int32Indices)
                ?: return ProfileAttempt(error = "truncated FBspNode")
            val iSurf = readIndex(reader, profile.int32Indices)
                ?: return ProfileAttempt(error = "truncated FBspNode")
            readIndex(reader, profile.int32Indices) ?: return ProfileAttempt(error = "truncated FBspNode") // iBack
            readIndex(reader, profile.int32Indices) ?: return ProfileAttempt(error = "truncated FBspNode") // iFront
            readIndex(reader, profile.int32Indices) ?: return ProfileAttempt(error = "truncated FBspNode") // iPlane
            readIndex(reader, profile.int32Indices) ?: return ProfileAttempt(error = "truncated FBspNode") // iCollisionBound
            if (!profile.omitRenderBound) {
                readIndex(reader, profile.int32Indices)
                    ?: return ProfileAttempt(error = "truncated FBspNode render bound")
            }
            if (reader.remaining < 3) return ProfileAttempt(error = "truncated FBspNode zone/verts")
            reader.readU8() // iZone[0]
            reader.readU8() // iZone[1]
            val numVerts = reader.readU8()
            if (profile.leafI16) {
                if (reader.remaining < 4) return ProfileAttempt(error = "truncated FBspNode iLeaf16")
                reader.readI16(); reader.readI16()
            } else {
                if (reader.remaining < 8) return ProfileAttempt(error = "truncated FBspNode iLeaf32")
                reader.readI32(); reader.readI32()
            }
            nodes += RawNode(iVertPool = iVertPool, iSurf = iSurf, numVertices = numVerts)
        }
        if (!skipArrayOwnerSuffix(reader, profile.transOwnerMode)) {
            return ProfileAttempt(error = "truncated Nodes owner suffix")
        }

        // Surfs (FBspSurf[])
        val surfCount = readArrayCount(reader, profile.transOwnerMode, 150_000)
            ?: return ProfileAttempt(error = "invalid Surfs count")
        val surfs = ArrayList<RawSurf>(min(surfCount, 65_536))
        for (i in 0 until surfCount) {
            val texRef = readIndex(reader, profile.int32Indices)
                ?: return ProfileAttempt(error = "truncated FBspSurf")
            if (reader.remaining < 4) return ProfileAttempt(error = "truncated FBspSurf")
            val polyFlags = reader.readU32()
            val pBase = readIndex(reader, profile.int32Indices)
                ?: return ProfileAttempt(error = "truncated FBspSurf")
            val vNormal = readIndex(reader, profile.int32Indices)
                ?: return ProfileAttempt(error = "truncated FBspSurf")
            val vTextureU = readIndex(reader, profile.int32Indices)
                ?: return ProfileAttempt(error = "truncated FBspSurf")
            val vTextureV = readIndex(reader, profile.int32Indices)
                ?: return ProfileAttempt(error = "truncated FBspSurf")
            readIndex(reader, profile.int32Indices) ?: return ProfileAttempt(error = "truncated FBspSurf") // iLightMap
            readIndex(reader, profile.int32Indices) ?: return ProfileAttempt(error = "truncated FBspSurf") // iBrushPoly
            if (reader.remaining < 4) return ProfileAttempt(error = "truncated FBspSurf")
            val panU = reader.readI16().toInt()
            val panV = reader.readI16().toInt()
            if (profile.hasSurfActor) {
                readIndex(reader, profile.int32Indices)
                    ?: return ProfileAttempt(error = "truncated FBspSurf Actor")
            }
            surfs += RawSurf(
                textureRef = texRef,
                polyFlags = polyFlags,
                pBase = pBase,
                vNormal = vNormal,
                vTextureU = vTextureU,
                vTextureV = vTextureV,
                panU = panU,
                panV = panV
            )
        }
        if (!skipArrayOwnerSuffix(reader, profile.transOwnerMode)) {
            return ProfileAttempt(error = "truncated Surfs owner suffix")
        }

        // Verts (FVert[])
        val vertCount = readArrayCount(reader, profile.transOwnerMode, 600_000)
            ?: return ProfileAttempt(error = "invalid Verts count")
        val vertPoints = IntArray(vertCount)
        for (i in 0 until vertCount) {
            val vp = readIndex(reader, profile.int32Indices)
                ?: return ProfileAttempt(error = "truncated FVert")
            readIndex(reader, profile.int32Indices) ?: return ProfileAttempt(error = "truncated FVert") // iSide
            vertPoints[i] = vp
        }
        if (!skipArrayOwnerSuffix(reader, profile.transOwnerMode)) {
            return ProfileAttempt(error = "truncated Verts owner suffix")
        }

        // Structural validation & triangle emission
        val batches = LinkedHashMap<String, MutableBatch>()
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var maxZ = -Float.MAX_VALUE

        var validNodes = 0
        var checkedNodes = 0
        var visiblePolys = 0
        var totalTriangles = 0
        var emittedVerts = 0

        for (node in nodes) {
            if (node.numVertices < 3) continue
            checkedNodes++

            if (node.iSurf !in surfs.indices) continue
            if (node.iVertPool < 0 || node.numVertices > 128) continue
            val vEnd = node.iVertPool.toLong() + node.numVertices.toLong()
            if (vEnd < node.iVertPool.toLong() || vEnd > vertPoints.size.toLong()) continue

            val surf = surfs[node.iSurf]
            if ((surf.polyFlags and Ue1BspParser.PF_INVISIBLE) != 0u) {
                validNodes++
                continue
            }

            val base = points.getOrNull(surf.pBase) ?: Vec3f()
            val rawN = vectors.getOrNull(surf.vNormal) ?: Vec3f(0f, 0f, 1f)
            val texU = vectors.getOrNull(surf.vTextureU) ?: Vec3f(1f, 0f, 0f)
            val texV = vectors.getOrNull(surf.vTextureV) ?: Vec3f(0f, 1f, 0f)
            val glN = normalize3(ueToGl(rawN, 1f))

            val poly = FloatArray(node.numVertices * 8)
            var polyOk = true
            for (k in 0 until node.numVertices) {
                val ptIdx = vertPoints[node.iVertPool + k]
                val pUe = points.getOrNull(ptIdx)
                if (pUe == null) {
                    polyOk = false
                    break
                }
                val pGl = ueToGl(pUe, worldScale)
                val dx = pUe.x - base.x
                val dy = pUe.y - base.y
                val dz = pUe.z - base.z
                val u = (dx * texU.x + dy * texU.y + dz * texU.z + surf.panU) / 256f
                val v = (dx * texV.x + dy * texV.y + dz * texV.z + surf.panV) / 256f
                if (!isFiniteVec3(pGl) || !u.isFinite() || !v.isFinite()) {
                    polyOk = false
                    break
                }
                minX = min(minX, pGl.x); minY = min(minY, pGl.y); minZ = min(minZ, pGl.z)
                maxX = max(maxX, pGl.x); maxY = max(maxY, pGl.y); maxZ = max(maxZ, pGl.z)
                val o = k * 8
                poly[o] = pGl.x; poly[o + 1] = pGl.y; poly[o + 2] = pGl.z
                poly[o + 3] = glN.x; poly[o + 4] = glN.y; poly[o + 5] = glN.z
                poly[o + 6] = u; poly[o + 7] = v
            }
            if (!polyOk) continue

            validNodes++
            val resolved = resolveUe1TextureKey(pkg, surf.textureRef)
            val batchKey = resolved.ifEmpty { "__untextured__" }
            val batch = batches.getOrPut(batchKey) {
                MutableBatch(
                    textureKey = batchKey,
                    textureRef = surf.textureRef,
                    polyFlags = surf.polyFlags,
                    masked = (surf.polyFlags and Ue1BspParser.PF_MASKED) != 0u,
                    translucent = (surf.polyFlags and Ue1BspParser.PF_TRANSLUCENT) != 0u,
                    twoSided = (surf.polyFlags and Ue1BspParser.PF_TWO_SIDED) != 0u,
                    unlit = (surf.polyFlags and PF_UNLIT) != 0u,
                    modulated = (surf.polyFlags and PF_MODULATED) != 0u,
                    uvsNormalized = false
                )
            }

            for (k in 1 until node.numVertices - 1) {
                batch.addVertex(poly, 0)
                batch.addVertex(poly, k * 8)
                batch.addVertex(poly, (k + 1) * 8)
                totalTriangles++
                emittedVerts += 3
            }
            visiblePolys++
        }

        if (totalTriangles == 0 || checkedNodes == 0) {
            return ProfileAttempt(error = "0 valid visible triangles")
        }

        val validRatio = validNodes.toDouble() / checkedNodes.toDouble()
        if (validRatio < 0.5) {
            return ProfileAttempt(error = "low structural index validity ratio")
        }

        val center = Vec3f((minX + maxX) * 0.5f, (minY + maxY) * 0.5f, (minZ + maxZ) * 0.5f)
        val rawRadius = sqrt(
            (maxX - minX) * (maxX - minX) +
                (maxY - minY) * (maxY - minY) +
                (maxZ - minZ) * (maxZ - minZ)
        ) * 0.5f
        val radius = if (rawRadius.isFinite()) max(1f, rawRadius) else 10f

        val consumedBytes = (exportSlice.size - reader.remaining).coerceAtLeast(0)
        val consumedRatio = if (exportSlice.isEmpty()) 0.0 else consumedBytes.toDouble() / exportSlice.size.toDouble()
        val score = validRatio * 100.0 + min(consumedRatio, 1.0) * 20.0 + min(totalTriangles * 0.001, 10.0)
        val diag = "${profile.name} | nodes=${nodes.size} surfs=${surfs.size} verts=${vertPoints.size} " +
            "pts=${points.size} vecs=${vectors.size} valid=${(validRatio * 100.0).toInt()}% " +
            "consumed=${(consumedRatio * 100.0).toInt()}%"

        val scene = BspScene(
            mapLabel = pkg.fileLabel,
            vectorCount = vectors.size,
            pointCount = points.size,
            nodeCount = nodes.size,
            surfCount = surfs.size,
            triangleCount = totalTriangles,
            boundsMin = Vec3f(minX, minY, minZ),
            boundsMax = Vec3f(maxX, maxY, maxZ),
            boundsCenter = center,
            boundsRadius = radius,
            batches = batches.values.map { it.freeze() },
            polygonCount = visiblePolys,
            vertexCount = emittedVerts,
            formatLabel = profile.name,
            parseDiagnostics = diag
        )
        return ProfileAttempt(scene = scene, score = score)
    }

    private fun extractUe1Polys(
        rawBytes: ByteArray,
        pkg: Ue1PackageReport,
        worldScale: Float
    ): Ue1BspParser.BspParseResult {
        val polyExports = pkg.exports.filter {
            it.classLabel.equals("Polys", ignoreCase = true) && it.serialSize > 0 && it.serialOffset >= 0
        }
        if (polyExports.isEmpty()) {
            return Ue1BspParser.BspParseResult(
                error = "No UModel or UPolys geometry exports found in UE1 .xcm package."
            )
        }

        for (ownerMode in listOf(TransOwnerMode.NONE, TransOwnerMode.SUFFIX, TransOwnerMode.PREFIX)) {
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
                if (start < 0 || start >= rawBytes.size || exp.serialSize <= 0 || exp.serialSize > rawBytes.size - start) continue
                val end = start + exp.serialSize

                val reader = Ue1PackageParser.LittleEndianReader(rawBytes.copyOfRange(start, end))
                if (!skipHasStack(reader, exp.objectFlags)) continue

                Ue1BspParser.parseTaggedProperties(reader, pkg) ?: continue
                if (ownerMode == TransOwnerMode.PREFIX) {
                    reader.readCompactIndex() ?: continue
                }
                if (reader.remaining < 8) continue
                val numPolys = reader.readI32()
                reader.readI32() // maxPolys
                if (numPolys <= 0 || numPolys > 200_000) continue
                if (ownerMode == TransOwnerMode.SUFFIX) {
                    reader.readCompactIndex() ?: continue
                }

                for (p in 0 until numPolys) {
                    val numVerts = reader.readCompactIndex() ?: break
                    if (numVerts < 0 || numVerts > 64 || reader.remaining < (4 + numVerts) * 12) break

                    val base = readVec3(reader)
                    val normal = readVec3(reader)
                    val texU = readVec3(reader)
                    val texV = readVec3(reader)
                    var okVerts = true
                    val ueVerts = Array(numVerts) {
                        val v = readVec3(reader)
                        if (!isFiniteVec3(v)) okVerts = false
                        v
                    }
                    if (!okVerts) break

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
                            twoSided = (polyFlags and Ue1BspParser.PF_TWO_SIDED) != 0u,
                            unlit = (polyFlags and PF_UNLIT) != 0u,
                            modulated = (polyFlags and PF_MODULATED) != 0u,
                            uvsNormalized = false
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
                        batch.addVertex(poly, 0)
                        batch.addVertex(poly, k * 8)
                        batch.addVertex(poly, (k + 1) * 8)
                        totalTriangles++
                        totalVertices += 3
                    }
                    totalPolys++
                }
            }

            if (totalTriangles > 0) {
                val center = Vec3f((minX + maxX) * 0.5f, (minY + maxY) * 0.5f, (minZ + maxZ) * 0.5f)
                val radius = max(1f, sqrt(
                    (maxX - minX) * (maxX - minX) +
                        (maxY - minY) * (maxY - minY) +
                        (maxZ - minZ) * (maxZ - minZ)
                ) * 0.5f)
                val label = when (ownerMode) {
                    TransOwnerMode.NONE -> XcmFormat.UE1_POLYS_BRUSH.label
                    TransOwnerMode.SUFFIX -> "UE1 Polys Brush (TTrans Suffix)"
                    TransOwnerMode.PREFIX -> "UE1 Polys Brush (TTrans)"
                }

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
                        formatLabel = label
                    )
                )
            }
        }

        return Ue1BspParser.BspParseResult(
            error = "UPolys exports were found, but produced 0 visible triangles."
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
        val version = r.readU32()
        val flags = r.readU32()
        val materialCount = r.readU32().toLong()
        val vertexCount = r.readU32().toLong()
        val polygonCount = r.readU32().toLong()
        repeat(6) { r.readF32() } // header bounds min/max
        if (version == 0u || version > 16u) {
            return Ue1BspParser.BspParseResult(error = "Unsupported XCM1 header version: $version")
        }
        if (version >= 2u && r.remaining >= 8) {
            r.readU32() // optional v2 map index
            r.readU32() // optional v2 extended flags
        }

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
                    twoSided = (combinedFlags and Ue1BspParser.PF_TWO_SIDED) != 0u,
                    unlit = (combinedFlags and PF_UNLIT) != 0u,
                    modulated = (combinedFlags and PF_MODULATED) != 0u,
                    uvsNormalized = true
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

    private fun skipHasStack(reader: Ue1PackageParser.LittleEndianReader, objFlags: UInt): Boolean {
        if ((objFlags and RF_HAS_STACK) == 0u) return true
        val node = reader.readCompactIndex() ?: return false
        reader.readCompactIndex() ?: return false
        if (reader.remaining < 12) return false
        reader.readU32(); reader.readU32(); reader.readI32()
        if (node != 0) reader.readCompactIndex() ?: return false
        return true
    }

    private fun readArrayCount(
        reader: Ue1PackageParser.LittleEndianReader,
        ownerMode: TransOwnerMode,
        maxCount: Int
    ): Int? {
        if (ownerMode == TransOwnerMode.PREFIX) {
            reader.readCompactIndex() ?: return null
        }
        val count = reader.readCompactIndex() ?: return null
        return if (count in 0..maxCount) count else null
    }

    private fun skipArrayOwnerSuffix(
        reader: Ue1PackageParser.LittleEndianReader,
        ownerMode: TransOwnerMode
    ): Boolean {
        if (ownerMode != TransOwnerMode.SUFFIX) return true
        return reader.readCompactIndex() != null
    }

    private fun readIndex(reader: Ue1PackageParser.LittleEndianReader, int32Mode: Boolean): Int? =
        if (int32Mode) {
            if (reader.remaining < 4) null else reader.readI32()
        } else {
            reader.readCompactIndex()
        }

    private fun isFiniteVec3(v: Vec3f): Boolean =
        v.x.isFinite() && v.y.isFinite() && v.z.isFinite()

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
        return if (len < 1e-6f || !len.isFinite()) Vec3f(0f, 1f, 0f) else Vec3f(v.x / len, v.y / len, v.z / len)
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
        val unlit: Boolean,
        val modulated: Boolean = false,
        val uvsNormalized: Boolean = false,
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
            interleavedVertices = data.copyOf(size),
            unlit = unlit,
            modulated = modulated,
            uvsNormalized = uvsNormalized
        )
    }
}
