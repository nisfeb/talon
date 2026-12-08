package io.nisfeb.talon.util

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.zlib.Z_NO_FLUSH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.inflate
import platform.zlib.inflateEnd
import platform.zlib.inflateInit2
import platform.zlib.z_stream

/**
 * Pure Kotlin/Native ZIP reader for `.zip` / `.wastickers` sticker packs on iOS
 * (reads the central directory and supports STORED + DEFLATE via `platform.zlib`).
 */
actual fun extractZipEntries(
    bytes: ByteArray,
    maxEntries: Int,
    maxEntryBytes: Int,
    maxTotalBytes: Int,
): List<Pair<String, ByteArray>> {
    fun u16(at: Int): Int = (bytes[at].toInt() and 0xff) or ((bytes[at + 1].toInt() and 0xff) shl 8)
    fun u32(at: Int): Long = u16(at).toLong() or (u16(at + 2).toLong() shl 16)

    // Locate End-of-Central-Directory (PK\x05\x06) near the tail.
    var eocd = -1
    val minPos = (bytes.size - 65557).coerceAtLeast(0)
    for (i in (bytes.size - 22) downTo minPos) {
        if (bytes[i] == 0x50.toByte() && bytes[i + 1] == 0x4B.toByte() &&
            bytes[i + 2] == 0x05.toByte() && bytes[i + 3] == 0x06.toByte()
        ) {
            eocd = i
            break
        }
    }
    if (eocd < 0) return emptyList()
    val cdSize = u32(eocd + 12).toInt()
    val cdOffset = u32(eocd + 16).toInt()
    if (cdOffset < 0 || cdSize < 0 || cdOffset + cdSize > bytes.size) return emptyList()

    val out = mutableListOf<Pair<String, ByteArray>>()
    var examined = 0
    var cumulative = 0
    var p = cdOffset
    val cdEnd = cdOffset + cdSize
    while (p + 46 <= cdEnd && examined < maxEntries && cumulative < maxTotalBytes) {
        examined++
        if (bytes[p] != 0x50.toByte() || bytes[p + 1] != 0x4B.toByte() ||
            bytes[p + 2] != 0x01.toByte() || bytes[p + 3] != 0x02.toByte()
        ) break
        val method = u16(p + 10)
        val compSize = u32(p + 20).toInt()
        val uncompSize = u32(p + 24).toInt()
        val nameLen = u16(p + 28)
        val extraLen = u16(p + 30)
        val commentLen = u16(p + 32)
        val localOffset = u32(p + 42).toInt()
        if (p + 46 + nameLen > cdEnd) break
        val fullName = bytes.decodeToString(p + 46, p + 46 + nameLen)
        p += 46 + nameLen + extraLen + commentLen
        if (fullName.endsWith("/") || fullName.startsWith("__MACOSX/")) continue
        val shortName = fullName.substringAfterLast('/')
        if (shortName.isBlank() || shortName.startsWith("._")) continue
        val remaining = maxTotalBytes - cumulative
        val cap = minOf(maxEntryBytes, remaining)
        if (compSize <= 0 || uncompSize <= 0 || uncompSize > cap) continue
        if (localOffset < 0 || localOffset + 30 > bytes.size) continue
        val lhNameLen = u16(localOffset + 26)
        val lhExtraLen = u16(localOffset + 28)
        val dataStart = localOffset + 30 + lhNameLen + lhExtraLen
        if (dataStart + compSize > bytes.size) continue
        val extracted = when (method) {
            0 -> if (compSize <= cap) bytes.copyOfRange(dataStart, dataStart + compSize) else null
            8 -> inflateRaw(bytes, dataStart, compSize, uncompSize, cap)
            else -> null
        }
        if (extracted != null && extracted.isNotEmpty()) {
            cumulative += extracted.size
            out += shortName to extracted
        }
    }
    return out
}

@OptIn(ExperimentalForeignApi::class)
private fun inflateRaw(
    src: ByteArray,
    offset: Int,
    compSize: Int,
    expectedSize: Int,
    maxBytes: Int,
): ByteArray? = memScoped {
    val dst = ByteArray(expectedSize.coerceIn(1, maxBytes))
    val stream = alloc<z_stream>()
    if (inflateInit2(stream.ptr, -15) != Z_OK) return null
    try {
        src.usePinned { srcPin ->
            dst.usePinned { dstPin ->
                stream.next_in = srcPin.addressOf(offset).reinterpret()
                stream.avail_in = compSize.toUInt()
                stream.next_out = dstPin.addressOf(0).reinterpret()
                stream.avail_out = dst.size.toUInt()
                val res = inflate(stream.ptr, Z_NO_FLUSH)
                if (res != Z_STREAM_END && res != Z_OK) return null
                val written = stream.total_out.toInt()
                if (written <= 0 || written > dst.size) null else dst.copyOf(written)
            }
        }
    } finally {
        inflateEnd(stream.ptr)
    }
}
