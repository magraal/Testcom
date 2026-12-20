package com.example.engine

const val UE1_PACKAGE_MAGIC: UInt = 0x9E2A83C1u
const val ENFORCER_TARGET_PACKAGE_VERSION = 69
const val ENFORCER_TARGET_LICENSEE_VERSION = 0

data class VfsEntry(
    val virtualPath: String,
    val realPath: String,
    val fileName: String,
    val extension: String,
    val folder: String,
    val sizeBytes: Long,
    val documentUri: String? = null
) {
    val isUe1Package: Boolean
        get() = extension in setOf(".u", ".unr", ".xcm", ".utx", ".uax", ".umx")
    val isMapFile: Boolean
        get() = extension in setOf(".xcm", ".unr")
    val isFromSaf: Boolean
        get() = !documentUri.isNullOrBlank()
}

data class Ue1HeaderVerification(
    val entry: VfsEntry,
    val validHeader: Boolean,
    val tagHex: String,
    val packageVersion: Int,
    val licenseeVersion: Int,
    val error: String = ""
) {
    val magicMatches: Boolean get() = tagHex.equals("0x9E2A83C1", ignoreCase = true)
    val version69Match: Boolean
        get() = magicMatches &&
            packageVersion == ENFORCER_TARGET_PACKAGE_VERSION &&
            licenseeVersion == ENFORCER_TARGET_LICENSEE_VERSION
}

data class Ue1Generation(
    val exportCount: Int,
    val nameCount: Int
)

data class Ue1NameEntry(
    val index: Int,
    val name: String,
    val flags: UInt
)

data class Ue1ImportEntry(
    val index: Int,
    val classPackage: String,
    val className: String,
    val packageRef: Int,
    val objectName: String
)

data class Ue1ExportEntry(
    val index: Int,
    val classLabel: String,
    val superRef: Int,
    val packageRef: Int,
    val objectName: String,
    val objectFlags: UInt,
    val serialSize: Int,
    val serialOffset: Int
)

data class Ue1PackageReport(
    val valid: Boolean,
    val error: String = "",
    val fileLabel: String = "",
    val totalBytes: Long = 0,
    val tag: UInt = 0u,
    val tagHex: String = "0x00000000",
    val packageVersion: Int = 0,
    val licenseeVersion: Int = 0,
    val packageFlags: UInt = 0u,
    val decodedFlags: List<String> = emptyList(),
    val guid: String = "",
    val nameCount: Int = 0,
    val nameOffset: Int = 0,
    val exportCount: Int = 0,
    val exportOffset: Int = 0,
    val importCount: Int = 0,
    val importOffset: Int = 0,
    val generations: List<Ue1Generation> = emptyList(),
    val names: List<Ue1NameEntry> = emptyList(),
    val imports: List<Ue1ImportEntry> = emptyList(),
    val exports: List<Ue1ExportEntry> = emptyList(),
    val headerPreviewHex: String = "",
    val parsedByNdk: Boolean = false
) {
    val magicMatches: Boolean get() = tag == UE1_PACKAGE_MAGIC
    val isTargetEnforcerVersion: Boolean
        get() = packageVersion == ENFORCER_TARGET_PACKAGE_VERSION &&
            licenseeVersion == ENFORCER_TARGET_LICENSEE_VERSION
}

enum class RenderMode(val nativeValue: Int, val label: String) {
    TEXTURED(0, "Textured"),
    SOLID_LIT(1, "Solid"),
    WIREFRAME(2, "Wire");

    fun next(): RenderMode = when (this) {
        TEXTURED -> SOLID_LIT
        SOLID_LIT -> WIREFRAME
        WIREFRAME -> TEXTURED
    }
}

data class Vec3f(
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f
)

data class BspMaterialBatch(
    val textureKey: String,
    val textureRef: Int,
    val polyFlags: UInt,
    val masked: Boolean,
    val translucent: Boolean,
    val twoSided: Boolean,
    /** Interleaved triangle vertices: x, y, z, nx, ny, nz, u, v (8 floats per vertex). */
    val interleavedVertices: FloatArray,
    val unlit: Boolean = false,
    val modulated: Boolean = false,
    val uvsNormalized: Boolean = false
) {
    val vertexCount: Int get() = interleavedVertices.size / 8
    val triangleCount: Int get() = vertexCount / 3

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BspMaterialBatch) return false
        return textureKey == other.textureKey &&
            textureRef == other.textureRef &&
            polyFlags == other.polyFlags &&
            masked == other.masked &&
            translucent == other.translucent &&
            twoSided == other.twoSided &&
            unlit == other.unlit &&
            modulated == other.modulated &&
            uvsNormalized == other.uvsNormalized &&
            interleavedVertices.contentEquals(other.interleavedVertices)
    }

    override fun hashCode(): Int {
        var result = textureKey.hashCode()
        result = 31 * result + textureRef
        result = 31 * result + polyFlags.hashCode()
        result = 31 * result + unlit.hashCode()
        result = 31 * result + modulated.hashCode()
        result = 31 * result + uvsNormalized.hashCode()
        result = 31 * result + interleavedVertices.contentHashCode()
        return result
    }
}

enum class XcmFormat(val label: String) {
    UE1_PACKAGE_BSP("UE1 v69 UModel"),
    UE1_POLYS_BRUSH("UE1 Polys Brush"),
    XCM_STANDALONE_BSP("XCM1 Standalone"),
    UNKNOWN("Unknown")
}

data class BspScene(
    val mapLabel: String,
    val vectorCount: Int,
    val pointCount: Int,
    val nodeCount: Int,
    val surfCount: Int,
    val triangleCount: Int,
    val boundsMin: Vec3f,
    val boundsMax: Vec3f,
    val boundsCenter: Vec3f,
    val boundsRadius: Float,
    val batches: List<BspMaterialBatch>,
    val referencedPackages: List<String> = emptyList(),
    val polygonCount: Int = nodeCount,
    val vertexCount: Int = batches.sumOf { it.vertexCount },
    val formatLabel: String = XcmFormat.UE1_PACKAGE_BSP.label,
    val parseDiagnostics: String = ""
)

data class Ue1Palette(
    val name: String,
    /** Packed ARGB integers (0xAARRGGBB) or RGBA colors decoded from UPalette. */
    val rgbaBytes: ByteArray
) {
    val colorCount: Int get() = rgbaBytes.size / 4

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Ue1Palette) return false
        return name == other.name && rgbaBytes.contentEquals(other.rgbaBytes)
    }

    override fun hashCode(): Int = 31 * name.hashCode() + rgbaBytes.contentHashCode()
}

data class Ue1MipLevel(
    val width: Int,
    val height: Int,
    val rgbaPixels: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Ue1MipLevel) return false
        return width == other.width &&
            height == other.height &&
            rgbaPixels.contentEquals(other.rgbaPixels)
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + rgbaPixels.contentHashCode()
        return result
    }
}

data class Ue1DecodedTexture(
    val name: String,
    val key: String,
    val width: Int,
    val height: Int,
    val masked: Boolean,
    val format: Int,
    val rgbaPixels: ByteArray,
    val paletteName: String = "",
    val noSmooth: Boolean = false,
    val twoSided: Boolean = false,
    val modulated: Boolean = false,
    val translucent: Boolean = false,
    val unlit: Boolean = false,
    val polyFlags: UInt = 0u,
    val mipLevels: List<Ue1MipLevel> = emptyList()
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Ue1DecodedTexture) return false
        return name == other.name &&
            key == other.key &&
            width == other.width &&
            height == other.height &&
            masked == other.masked &&
            noSmooth == other.noSmooth &&
            twoSided == other.twoSided &&
            modulated == other.modulated &&
            translucent == other.translucent &&
            unlit == other.unlit &&
            polyFlags == other.polyFlags &&
            format == other.format &&
            rgbaPixels.contentEquals(other.rgbaPixels) &&
            mipLevels == other.mipLevels
    }

    override fun hashCode(): Int {
        var result = key.hashCode()
        result = 31 * result + width
        result = 31 * result + height
        result = 31 * result + polyFlags.hashCode()
        result = 31 * result + rgbaPixels.contentHashCode()
        result = 31 * result + mipLevels.hashCode()
        return result
    }
}

data class EngineTelemetry(
    val posX: Float = 0f,
    val posY: Float = 2.6f,
    val posZ: Float = 8.4f,
    val yawDeg: Float = 0f,
    val pitchDeg: Float = -16f,
    val fps: Float = 0f,
    val bspTriangles: Int = 0,
    val bspBatches: Int = 0,
    val uploadedTextures: Int = 0,
    val activeMap: String = "",
    val renderMode: RenderMode = RenderMode.TEXTURED,
    val glVersion: String = "Initializing…",
    val glRenderer: String = "OpenGL ES 3.0",
    val glVendor: String = "",
    val usingNdk: Boolean = false
)

data class SelfTestCheck(
    val name: String,
    val passed: Boolean,
    val detail: String
)

data class RepoFileItem(
    val path: String,
    val role: String,
    val category: String
)
