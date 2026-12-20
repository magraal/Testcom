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
        get() = extension in setOf(".u", ".unr", ".utx", ".uax", ".umx")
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

data class EngineTelemetry(
    val posX: Float = 0f,
    val posY: Float = 2.6f,
    val posZ: Float = 8.4f,
    val yawDeg: Float = 0f,
    val pitchDeg: Float = -16f,
    val fps: Float = 0f,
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
