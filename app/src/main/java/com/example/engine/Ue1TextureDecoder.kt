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
    private const val PF_MODULATED = 0x00000040u
    private const val PF_NO_SMOOTH = 0x00000800u
    private const val PF_UNLIT = 0x00400000u

    private fun isValidSlice(totalSize: Int, offset: Int, size: Int): Boolean {
        if (offset < 0 || size <= 0) return false
        return offset < totalSize && size <= (totalSize - offset)
    }

    private fun decodeIndicesToRgba(
        indices: ByteArray,
        pixelCount: Int,
        palette: Ue1Palette?,
        masked: Boolean
    ): ByteArray {
        val rgba = ByteArray(pixelCount * 4)
        val palBytes = palette?.rgbaBytes
        val palCount = palette?.colorCount ?: 0
        for (i in 0 until pixelCount) {
            val idx = indices[i].toInt() and 0xFF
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
        return rgba
    }

    private fun selectPalette(
        paletteRef: Int,
        textureName: String,
        localPalettes: Map<Int, Ue1Palette>
    ): Ue1Palette? {
        if (paletteRef > 0) {
            localPalettes[paletteRef]?.let { return it }
        }
        val lowerTex = textureName.lowercase(Locale.ROOT)
        if (lowerTex.isNotEmpty()) {
            localPalettes.values.firstOrNull { pal ->
                val lowerPal = pal.name.lowercase(Locale.ROOT)
                lowerPal == lowerTex || lowerPal.startsWith(lowerTex) || lowerTex.startsWith(lowerPal)
            }?.let { return it }
        }
        return localPalettes.values.firstOrNull()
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
            if (prop.type == 3 && prop.boolValue) polyFlags = polyFlags or Ue1BspParser.PF_MASKED
        }
        props["bnosmooth"]?.let { prop ->
            if (prop.type == 3 && prop.boolValue) polyFlags = polyFlags or PF_NO_SMOOTH
        }
        props["btwosided"]?.let { prop ->
            if (prop.type == 3 && prop.boolValue) polyFlags = polyFlags or Ue1BspParser.PF_TWO_SIDED
        }
        props["bmodulated"]?.let { prop ->
            if (prop.type == 3 && prop.boolValue) polyFlags = polyFlags or PF_MODULATED
        }
        props["btransparent"]?.let { prop ->
            if (prop.type == 3 && prop.boolValue) polyFlags = polyFlags or Ue1BspParser.PF_TRANSLUCENT
        }
        props["balphatexture"]?.let { prop ->
            if (prop.type == 3 && prop.boolValue) polyFlags = polyFlags or Ue1BspParser.PF_TRANSLUCENT
        }
        props["bunlit"]?.let { prop ->
            if (prop.type == 3 && prop.boolValue) polyFlags = polyFlags or PF_UNLIT
        }

        if (format != TEXF_P8) return null

        val mipCount = reader.readCompactIndex() ?: return null
        if (mipCount <= 0 || mipCount > 16) return null

        val palette = selectPalette(paletteRef, exp.objectName, localPalettes)
        val masked = (polyFlags and Ue1BspParser.PF_MASKED) != 0u
        val noSmooth = (polyFlags and PF_NO_SMOOTH) != 0u
        val twoSided = (polyFlags and Ue1BspParser.PF_TWO_SIDED) != 0u
        val modulated = (polyFlags and PF_MODULATED) != 0u
        val translucent = (polyFlags and Ue1BspParser.PF_TRANSLUCENT) != 0u
        val unlit = (polyFlags and PF_UNLIT) != 0u

        val decodedMips = ArrayList<Ue1MipLevel>(mipCount)
        var prevW = Int.MAX_VALUE
        var prevH = Int.MAX_VALUE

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

            val mw = if (uSz > 0) uSz else if (m == 0) metaU else 0
            val mh = if (vSz > 0) vSz else if (m == 0) metaV else 0
            if (mw <= 0 || mh <= 0 || mw > MAX_TEX_DIM || mh > MAX_TEX_DIM) continue

            val pixelCountLong = mw.toLong() * mh.toLong()
            if (pixelCountLong <= 0L || pixelCountLong > (Int.MAX_VALUE / 4).toLong()) continue
            val pixelCount = pixelCountLong.toInt()
            if (mipBytes.size < pixelCount) continue

            // Keep strictly halving/monotonic mipmap chain starting from the largest valid mip.
            if (decodedMips.isEmpty() || (mw == maxOf(1, prevW / 2) && mh == maxOf(1, prevH / 2))) {
                val rgba = decodeIndicesToRgba(mipBytes, pixelCount, palette, masked)
                decodedMips += Ue1MipLevel(width = mw, height = mh, rgbaPixels = rgba)
                prevW = mw
                prevH = mh
            }
        }

        val base = decodedMips.firstOrNull() ?: return null
        val key = "${packagePrefix.lowercase(Locale.ROOT)}.${exp.objectName.lowercase(Locale.ROOT)}"
        return Ue1DecodedTexture(
            name = exp.objectName,
            key = key,
            width = base.width,
            height = base.height,
            masked = masked,
            format = format,
            rgbaPixels = base.rgbaPixels,
            paletteName = palette?.name ?: "Grayscale",
            noSmooth = noSmooth,
            twoSided = twoSided,
            modulated = modulated,
            translucent = translucent,
            unlit = unlit,
            polyFlags = polyFlags,
            mipLevels = decodedMips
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
