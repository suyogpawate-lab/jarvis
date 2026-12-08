package com.example.voice

import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipInputStream

/**
 * Pure Kotlin reader for NumPy `.npz` / Kokoro `.bin` voice embedding archives
 * (standard ZIP archives containing `.npy` v1/v2 float32 arrays).
 *
 * Supports:
 *  - KittenTTS 2 Pico `voices_en.npz`: `(510, 256)` float32 per voice (`otis.npy`, `eleanor.npy`, ...)
 *  - Kokoro-82M `voices-v1.0.bin`: `(510, 1, 256)` float32 per voice (`am_eric.npy`, `bm_george.npy`, ...)
 */
object NpzVoiceReader {

    data class VoiceStyleTable(
        val voiceName: String,
        val rows: Int,
        val dim: Int,
        val data: FloatArray
    ) {
        fun styleRowForTokenCount(tokenCount: Int): FloatArray {
            val safeIdx = (tokenCount - 1).coerceIn(0, (rows - 1).coerceAtLeast(0))
            val out = FloatArray(dim)
            val offset = safeIdx * dim
            if (offset + dim <= data.size) {
                System.arraycopy(data, offset, out, 0, dim)
            }
            return out
        }
    }

    fun listVoiceNames(archiveFile: File): List<String> {
        if (!archiveFile.isFile) return emptyList()
        val names = mutableListOf<String>()
        ZipInputStream(FileInputStream(archiveFile).buffered()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && entry.name.endsWith(".npy")) {
                    names.add(entry.name.removeSuffix(".npy"))
                }
                entry = zis.nextEntry
            }
        }
        return names.sorted()
    }

    fun loadVoice(archiveFile: File, voiceKey: String): VoiceStyleTable {
        require(archiveFile.isFile) { "Voice archive not found: ${archiveFile.name}" }
        val normalized = voiceKey.trim().lowercase().removeSuffix(".npy")
        val targetEntry = "$normalized.npy"

        ZipInputStream(FileInputStream(archiveFile).buffered()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && entry.name.equals(targetEntry, ignoreCase = true)) {
                    val bytes = zis.readBytes()
                    return parseNpyFloat32(normalized, bytes)
                }
                entry = zis.nextEntry
            }
        }
        throw IllegalArgumentException("Voice '$voiceKey' not found in ${archiveFile.name}")
    }

    private fun parseNpyFloat32(name: String, raw: ByteArray): VoiceStyleTable {
        require(raw.size > 16) { "Invalid .npy entry: $name" }
        // Magic: 0x93 'N' 'U' 'M' 'P' 'Y'
        require(
            raw[0] == 0x93.toByte() &&
                raw[1] == 'N'.code.toByte() &&
                raw[2] == 'U'.code.toByte() &&
                raw[3] == 'M'.code.toByte() &&
                raw[4] == 'P'.code.toByte() &&
                raw[5] == 'Y'.code.toByte()
        ) { "Corrupt .npy magic header in $name" }

        val major = raw[6].toInt() and 0xFF
        val headerLen: Int
        val headerStart: Int
        if (major == 1) {
            headerLen = (raw[8].toInt() and 0xFF) or ((raw[9].toInt() and 0xFF) shl 8)
            headerStart = 10
        } else {
            val bb = ByteBuffer.wrap(raw, 8, 4).order(ByteOrder.LITTLE_ENDIAN)
            headerLen = bb.int
            headerStart = 12
        }

        val dataOffset = headerStart + headerLen
        require(dataOffset < raw.size) { "Truncated .npy header in $name" }

        val headerStr = String(raw, headerStart, headerLen, Charsets.ISO_8859_1)
        val shapeMatch = Regex("'shape'\\s*:\\s*\\(([^)]*)\\)").find(headerStr)
            ?: error("Missing shape in .npy header for $name")
        val dims = shapeMatch.groupValues[1]
            .split(",")
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it > 0 }
        require(dims.isNotEmpty()) { "Empty shape in .npy header for $name" }

        val descrMatch = Regex("'descr'\\s*:\\s*'([^']+)'").find(headerStr)
        val descr = descrMatch?.groupValues?.get(1) ?: "<f4"
        val isBigEndian = descr.startsWith(">")
        val isFloat16 = descr.endsWith("f2")

        val byteCount = raw.size - dataOffset
        val bb = ByteBuffer.wrap(raw, dataOffset, byteCount)
            .order(if (isBigEndian) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN)

        val totalFloats = dims.fold(1) { acc, d -> acc * d }
        val floats = FloatArray(totalFloats)
        if (isFloat16) {
            for (i in 0 until totalFloats) {
                floats[i] = halfToFloat(bb.short.toInt() and 0xFFFF)
            }
        } else {
            for (i in 0 until totalFloats) {
                floats[i] = bb.float
            }
        }

        val dim = dims.last()
        val rows = (totalFloats / dim).coerceAtLeast(1)
        return VoiceStyleTable(voiceName = name, rows = rows, dim = dim, data = floats)
    }

    private fun halfToFloat(hbits: Int): Float {
        var mant = hbits and 0x03FF
        var exp = hbits and 0x7C00
        if (exp == 0x7C00) {
            exp = 0x3FC00
        } else if (exp != 0) {
            exp += 0x1C000
            if (mant == 0 && exp > 0x1C400) {
                return java.lang.Float.intBitsToFloat(((hbits and 0x8000) shl 16) or (exp shl 13) or 0x3FF)
            }
        } else if (mant != 0) {
            exp = 0x1C400
            do {
                mant = mant shl 1
                exp -= 0x400
            } while ((mant and 0x400) == 0)
            mant = mant and 0x3FF
        }
        return java.lang.Float.intBitsToFloat(((hbits and 0x8000) shl 16) or ((exp or mant) shl 13))
    }
}
