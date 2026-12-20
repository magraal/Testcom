package com.example.engine

import android.graphics.Bitmap
import java.util.Locale

/**
 * UE1 UPalette and TEXF_P8 UTexture decoder.
 * Mirrors app/src/main/cpp/engine/ue1/ue1_texture.cpp for live preview, texture gallery,
 * and unit testing.
 */
object Ue1TextureDecoder {

    private const val TEXF_P8 = 0
    private const val MAX_TEX_DIM = 2048

    private fun isValidSlice(totalSize: Int, offset: Int, size: Int): Boolean {
        if (offset < 0 || size <= 0) return false
        return offset < totalSize && size <= (totalSize - offset)
    }

    fun deterministicColor(key: String): FloatArray {
        var hash = 2166136261u
        for (ch in key) {
            hash = hash xor (ch.code.toUInt() and 0xFFu)
            hash *= 16777619u
        }
        val r = 0.28f + ((hash and 0xFFu).toFloat() / 255f) * 0.48f
        val g = 0.34f + (((hash shr 8) and 0xFFu).toFloat() / 255f) * 0.46f
        val b = 0.42f + (((hash shr 16) and 0xFFu).toFloat() / 255f) * 0.44f
        return floatArrayOf(r, g, b)
    }

    fun decodePalette(
        rawBytes: ByteArray,
        pkg: Ue1PackageReport,
        exp: Ue1ExportEntry
    ): Ue1Palette? {
        if (!isValidSlice(rawBytes.size, exp.serialOffset, exp.serialSize)) return null
        val start = exp.serialOffset
        val end = start + exp.serialSize

        val reader = Ue1PackageParser.LittleEndianReader(rawBytes.copyOfRange(start, end))
        Ue1BspParser.parseTaggedProperties(reader, pkg) ?: return null

        val colorCount = reader.readCompactIndex() ?: return null
        if (colorCount <= 0 || colorCount > 1024 || reader.remaining < colorCount * 4) return null

        val rgba = reader.readBytes(colorCount * 4)
        return Ue1Palette(name = exp.objectName, rgbaBytes = rgba)
    }

    fun decodeP8Texture(
        rawBytes: ByteArray,
        pkg: Ue1PackageReport,
        exp: Ue1ExportEntry,
        localPalettes: Map<Int, Ue1Palette>,
        packagePrefix: String = "local"
    ): Ue1DecodedTexture? {
        if (!isValidSlice(rawBytes.size, exp.serialOffset, exp.serialSize)) return null
        val start = exp.serialOffset
        val end = start + exp.serialSize

        val reader = Ue1PackageParser.LittleEndianReader(rawBytes.copyOfRange(start, end))
        val props = Ue1BspParser.parseTaggedProperties(reader, pkg) ?: return null

        var paletteRef = 0
        var format = TEXF_P8
        var metaU = 0
        var metaV = 0
        var polyFlags = 0u

        props["palette"]?.let { prop ->
            if (prop.type == 5 && prop.payload.isNotEmpty()) {
                paletteRef = Ue1PackageParser.LittleEndianReader(prop.payload).readCompactIndex() ?: 0
            }
        }
        props["format"]?.let { prop ->
            if (prop.type == 1 && prop.payload.isNotEmpty()) {
                format = prop.payload[0].toInt() and 0xFF
            }
        }
        props["usize"]?.let { prop ->
            if (prop.type == 2 && prop.payload.size >= 4) {
                metaU = Ue1PackageParser.LittleEndianReader(prop.payload).readI32()
            }
        }
        props["vsize"]?.let { prop ->
            if (prop.type == 2 && prop.payload.size >= 4) {
                metaV = Ue1PackageParser.LittleEndianReader(prop.payload).readI32()
            }
        }
        props["polyflags"]?.let { prop ->
            if (prop.type == 2 && prop.payload.size >= 4) {
                polyFlags = Ue1PackageParser.LittleEndianReader(prop.payload).readU32()
            }
        }
        props["bmasked"]?.let { prop ->
            if (prop.type == 3 && prop.boolValue) {
                polyFlags = polyFlags or Ue1BspParser.PF_MASKED
            }
        }

        if (format != TEXF_P8) return null

        val mipCount = reader.readCompactIndex() ?: return null
        if (mipCount <= 0 || mipCount > 16) return null

        var indices: ByteArray? = null
        var width = 0
        var height = 0

        for (m in 0 until mipCount) {
            if (pkg.packageVersion >= 63) {
                if (reader.remaining < 4) return null
                reader.readU32() // lazy offset
            }
            val dataLen = reader.readCompactIndex() ?: return null
            if (dataLen < 0 || dataLen > reader.remaining) return null
            val mipBytes = if (dataLen > 0) reader.readBytes(dataLen) else ByteArray(0)

            if (reader.remaining < 10) return null
            val uSz = reader.readI32()
            val vSz = reader.readI32()
            reader.readU8() // uBits
            reader.readU8() // vBits

            if (m == 0) {
                indices = mipBytes
                width = if (uSz > 0) uSz else metaU
                height = if (vSz > 0) vSz else metaV
            }
        }

        val mip0 = indices ?: return null
        if (width <= 0 || height <= 0 || width > MAX_TEX_DIM || height > MAX_TEX_DIM) return null
        val pixelCountLong = width.toLong() * height.toLong()
        if (pixelCountLong <= 0L || pixelCountLong > (Int.MAX_VALUE / 4).toLong()) return null
        val pixelCount = pixelCountLong.toInt()
        if (mip0.isEmpty() || mip0.size < pixelCount) return null

        val palette = when {
            paletteRef > 0 -> localPalettes[paletteRef]
            else -> null
        } ?: localPalettes.values.firstOrNull()

        val masked = (polyFlags and Ue1BspParser.PF_MASKED) != 0u
        val rgba = ByteArray(pixelCount * 4)
        val palBytes = palette?.rgbaBytes
        val palCount = palette?.colorCount ?: 0

        for (i in 0 until pixelCount) {
            val idx = mip0[i].toInt() and 0xFF
            val outIdx = i * 4
            if (palBytes != null && idx < palCount) {
                val pIdx = idx * 4
                rgba[outIdx] = palBytes[pIdx]
                rgba[outIdx + 1] = palBytes[pIdx + 1]
                rgba[outIdx + 2] = palBytes[pIdx + 2]
                rgba[outIdx + 3] = if (masked && idx == 0) 0 else 255.toByte()
            } else {
                val gray = idx.toByte()
                rgba[outIdx] = gray
                rgba[outIdx + 1] = gray
                rgba[outIdx + 2] = gray
                rgba[outIdx + 3] = if (masked && idx == 0) 0 else 255.toByte()
            }
        }

        val key = "${packagePrefix.lowercase(Locale.ROOT)}.${exp.objectName.lowercase(Locale.ROOT)}"
        return Ue1DecodedTexture(
            name = exp.objectName,
            key = key,
            width = width,
            height = height,
            masked = masked,
            format = format,
            rgbaPixels = rgba,
            paletteName = palette?.name ?: "Grayscale"
        )
    }

    fun decodeAllP8Textures(
        rawBytes: ByteArray,
        pkg: Ue1PackageReport,
        packagePrefix: String = "local"
    ): List<Ue1DecodedTexture> {
        val palettes = LinkedHashMap<Int, Ue1Palette>()
        pkg.exports.forEachIndexed { idx, exp ->
            if (exp.classLabel == "Palette") {
                decodePalette(rawBytes, pkg, exp)?.let { pal ->
                    palettes[idx + 1] = pal
                }
            }
        }

        val results = ArrayList<Ue1DecodedTexture>()
        for (exp in pkg.exports) {
            if (exp.classLabel == "Texture") {
                decodeP8Texture(rawBytes, pkg, exp, palettes, packagePrefix)?.let {
                    results += it
                }
            }
        }
        return results
    }

    /** Converts a decoded RGBA8 P8 texture into an Android Bitmap for thumbnail previews. */
    fun toBitmap(texture: Ue1DecodedTexture): Bitmap {
        val w = texture.width
        val h = texture.height
        val countLong = w.toLong() * h.toLong()
        val expectedBytes = countLong * 4L
        if (w <= 0 || h <= 0 || w > MAX_TEX_DIM || h > MAX_TEX_DIM ||
            countLong <= 0L || expectedBytes > texture.rgbaPixels.size.toLong()
        ) {
            // Safe 2x2 fallback bitmap instead of crashing on malformed texture metadata
            val fallback = intArrayOf(
                0xFF4B5E6F.toInt(), 0xFF313F4B.toInt(),
                0xFF313F4B.toInt(), 0xFF4B5E6F.toInt()
            )
            return Bitmap.createBitmap(fallback, 2, 2, Bitmap.Config.ARGB_8888)
        }
        val count = countLong.toInt()
        val pixels = IntArray(count)
        val rgba = texture.rgbaPixels
        for (i in 0 until count) {
            val o = i * 4
            val r = rgba[o].toInt() and 0xFF
            val g = rgba[o + 1].toInt() and 0xFF
            val b = rgba[o + 2].toInt() and 0xFF
            val a = rgba[o + 3].toInt() and 0xFF
            pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }
}
