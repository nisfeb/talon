package io.nisfeb.talon.util

/**
 * [bytes] without what a picture says about where, when and on what it
 * was taken. Uploads land public at their URL (2026-10-11).
 *
 * JPEG keeps the image and what decodes it: JFIF, an ICC colour profile,
 * Adobe's colour marker, the tables, frames and scans. Every other APPn
 * segment and every comment goes: EXIF with its GPS, XMP, IPTC, maker
 * notes, and the multi-picture index. The extra pictures that index
 * points at (thumbnails, HDR gain maps) follow the end marker and go
 * too. Only the orientation tag comes back, so a photo stays upright.
 *
 * PNG drops its text, EXIF and time chunks, and anything after IEND.
 *
 * GIF keeps its frames, their timing and its looping: comments, and every
 * application block but looping and the ICC profile (XMP among them),
 * go, and anything after the trailer. Re-encoded, a GIF went as one
 * frame of JPEG: it moved in the composer and stood still once sent (a
 * user's report, 2026-11-01).
 *
 * WebP drops EXIF and XMP RIFF chunks and clears their VP8X flags while
 * keeping VP8/VP8L pixels, alpha, ICC profile, and ANIM/ANMF animation
 * frames intact (essential for transparent and animated stickers).
 *
 * Anything else (HEIC, BMP) or a file that does not parse is decoded and
 * re-encoded to a metadata-free JPEG by [reencodeStrippingMetadata], so an
 * attached raw HEIC photo cannot leak its GPS even though the byte-level
 * strip above does not understand those containers. Only a file that
 * cannot be decoded as an image at all goes as it came.
 */
fun stripImageMetadata(bytes: ByteArray): ByteArray = runCatching {
    when {
        bytes.size > 4 && bytes[0] == FF && bytes[1] == 0xD8.toByte() && bytes[2] == FF -> stripJpeg(bytes)
        bytes.size > 8 && PNG_SIGNATURE.indices.all { bytes[it] == PNG_SIGNATURE[it] } -> stripPng(bytes)
        bytes.size > 13 && (bytes.has(0, "GIF87a") || bytes.has(0, "GIF89a")) -> stripGif(bytes)
        bytes.size > 12 && bytes.has(0, "RIFF") && bytes.has(8, "WEBP") -> stripWebp(bytes)
        else -> null
    }
}.getOrNull() ?: reencodeStrippingMetadata(bytes) ?: bytes

/**
 * Decode [bytes] and re-encode to a JPEG carrying no metadata, or null if it
 * cannot be decoded as an image. The fallback for formats the byte-level strip
 * does not parse (WebP, HEIC) and for a corrupt-but-renderable file: the
 * decoded pixels hold no EXIF/GPS and the platform JPEG encoders write none.
 * Lossy (a re-compression) — the accepted cost of guaranteeing no leak over
 * passing the original through untouched.
 */
internal expect fun reencodeStrippingMetadata(bytes: ByteArray): ByteArray?

private const val FF = 0xFF.toByte()
private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
private val PNG_DROPPED = setOf("tEXt", "zTXt", "iTXt", "eXIf", "tIME")

private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xff
private fun be16(b: ByteArray, i: Int) = u8(b, i) shl 8 or u8(b, i + 1)
private fun be32(b: ByteArray, i: Int) = be16(b, i) shl 16 or be16(b, i + 2)
private fun ByteArray.has(at: Int, ascii: String) =
    at + ascii.length <= size && ascii.indices.all { this[at + it] == ascii[it].code.toByte() }

private fun stripJpeg(b: ByteArray): ByteArray? {
    val out = ByteArray(b.size + 36)
    var n = 0
    fun put(from: Int, to: Int) { b.copyInto(out, n, from, to); n += to - from }
    put(0, 2)
    var turned = false
    var i = 2
    while (i < b.size) {
        if (b[i] != FF) return null
        var m = i + 1
        while (m < b.size && b[m] == FF) m++
        if (m >= b.size) return null
        val marker = u8(b, m)
        when {
            marker == 0xD9 -> { put(m - 1, m + 1); return out.copyOf(n) }
            marker in 0xD0..0xD7 || marker == 0x01 -> { put(m - 1, m + 1); i = m + 1 }
            else -> {
                val end = m + 1 + be16(b, m + 1)
                if (end <= m + 2 || end > b.size) return null
                val body = m + 3
                val kept = when (marker) {
                    0xE0 -> b.has(body, "JFIF\u0000")
                    0xE2 -> b.has(body, "ICC_PROFILE\u0000")
                    0xEE -> true
                    in 0xE1..0xEF, 0xFE -> false
                    else -> true
                }
                if (kept) put(m - 1, end)
                else if (marker == 0xE1 && !turned) orientation(b, body, end)?.let { o ->
                    turned = true
                    upright(o).copyInto(out, n); n += 36
                }
                i = end
                if (marker == 0xDA) {
                    // The scan runs to the next marker: an FF not stuffed
                    // with 00 and not a restart.
                    var j = i
                    while (j + 1 < b.size && !(b[j] == FF && u8(b, j + 1).let { it != 0 && it !in 0xD0..0xD7 })) j++
                    if (j + 1 >= b.size) { put(i, b.size); return out.copyOf(n) }
                    put(i, j)
                    i = j
                }
            }
        }
    }
    return out.copyOf(n)
}

/** The EXIF orientation in an APP1 body, when it turns the picture. */
private fun orientation(b: ByteArray, at: Int, end: Int): Int? {
    if (!b.has(at, "Exif\u0000\u0000")) return null
    val t = at + 6
    val le = when {
        b.has(t, "II") -> true
        b.has(t, "MM") -> false
        else -> return null
    }
    fun u16(i: Int) = if (le) u8(b, i) or (u8(b, i + 1) shl 8) else be16(b, i)
    fun u32(i: Int) = if (le) u16(i) or (u16(i + 2) shl 16) else be32(b, i)
    if (t + 8 > end) return null
    val ifd = t + u32(t + 4)
    if (ifd < t || ifd + 2 > end) return null
    for (k in 0 until u16(ifd)) {
        val e = ifd + 2 + 12 * k
        if (e + 12 > end) return null
        if (u16(e) == 0x0112) return u16(e + 8).takeIf { it in 2..8 }
    }
    return null
}

/** A 36-byte APP1 holding only [orientation]. */
private fun upright(orientation: Int): ByteArray = byteArrayOf(
    FF, 0xE1.toByte(), 0, 34,
    'E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0,
    'M'.code.toByte(), 'M'.code.toByte(), 0, 42, 0, 0, 0, 8,
    0, 1,
    0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, orientation.toByte(), 0, 0,
    0, 0, 0, 0,
)

private fun stripPng(b: ByteArray): ByteArray? {
    val out = ByteArray(b.size)
    PNG_SIGNATURE.copyInto(out)
    var n = PNG_SIGNATURE.size
    var i = n
    while (i + 12 <= b.size) {
        val len = be32(b, i)
        if (len < 0 || i + 12 + len > b.size) return null
        val type = b.decodeToString(i + 4, i + 8)
        val end = i + 12 + len
        if (type !in PNG_DROPPED) { b.copyInto(out, n, i, end); n += end - i }
        i = end
        if (type == "IEND") return out.copyOf(n)
    }
    return null
}

/** GIF's application blocks kept: looping (Netscape's, and the older ANIMEXTS) and the colour profile. */
private val GIF_APPS_KEPT = listOf("NETSCAPE2.0", "ANIMEXTS1.0", "ICCRGBG1")

/**
 * A GIF's header and screen, then its blocks to the trailer: frames and
 * their timing kept, comments and other application blocks dropped. One
 * that ends without a trailer is given one; one whose blocks run past its
 * end is not parsed.
 */
private fun stripGif(b: ByteArray): ByteArray? {
    fun table(flags: Int) = if (flags and 0x80 != 0) 3 * (1 shl ((flags and 7) + 1)) else 0
    /** Where the sub-blocks from [at] end, past their empty one, or null where they run off the end. */
    fun blocksEnd(at: Int): Int? {
        var j = at
        while (j < b.size) {
            val len = u8(b, j)
            if (len == 0) return j + 1
            j += 1 + len
        }
        return null
    }
    val out = ByteArray(b.size + 1)
    var n = 0
    fun put(from: Int, to: Int) { b.copyInto(out, n, from, to); n += to - from }
    var i = 13 + table(u8(b, 10))
    if (i > b.size) return null
    put(0, i)
    while (i < b.size) {
        when (u8(b, i)) {
            0x3B -> { put(i, i + 1); return out.copyOf(n) }
            0x2C -> {
                if (i + 10 > b.size) return null
                val end = blocksEnd(i + 10 + table(u8(b, i + 9)) + 1) ?: return null
                put(i, end)
                i = end
            }
            0x21 -> {
                if (i + 2 > b.size) return null
                val end = blocksEnd(i + 2) ?: return null
                val kept = when (u8(b, i + 1)) {
                    0xF9, 0x01 -> true // a frame's timing; text drawn as a frame
                    0xFF -> GIF_APPS_KEPT.any { b.has(i + 3, it) }
                    else -> false
                }
                if (kept) put(i, end)
                i = end
            }
            else -> return null
        }
    }
    out[n++] = 0x3B
    return out.copyOf(n)
}

private val WEBP_DROPPED = setOf("EXIF", "XMP ")

/**
 * A WebP RIFF container without its EXIF and XMP metadata chunks.
 * Preserves VP8/VP8L image data, alpha (ALPH), ICC profile (ICCP), and
 * animation frames (ANIM/ANMF), and clears the EXIF/XMP bits (0x08/0x04)
 * in any VP8X extended header so strict decoders stay happy (RFC 9649).
 */
internal fun stripWebp(b: ByteArray): ByteArray? {
    if (b.size < 12 || !b.has(0, "RIFF") || !b.has(8, "WEBP")) return null
    fun le32(at: Int): Long =
        u8(b, at).toLong() or
            (u8(b, at + 1).toLong() shl 8) or
            (u8(b, at + 2).toLong() shl 16) or
            (u8(b, at + 3).toLong() shl 24)
    val riffSize = le32(4)
    val limit = (8L + riffSize).coerceAtMost(b.size.toLong()).toInt()
    if (limit < 12) return null

    val out = ByteArray(limit)
    b.copyInto(out, 0, 0, 12)
    var n = 12
    var i = 12
    var chunks = 0
    while (i + 8 <= limit) {
        val type = b.decodeToString(i, i + 4)
        val len = le32(i + 4)
        if (len < 0 || i + 8 + len > limit) return null
        val padded = (len + (len and 1L)).toInt()
        val end = (i + 8 + padded).coerceAtMost(limit)
        if (type !in WEBP_DROPPED) {
            b.copyInto(out, n, i, end)
            // Clear EXIF (bit 3 = 0x08) and XMP (bit 2 = 0x04) flags in VP8X.
            if (type == "VP8X" && len >= 10) {
                out[n + 8] = (out[n + 8].toInt() and (0x08 or 0x04).inv()).toByte()
            }
            n += end - i
            chunks++
        }
        i += 8 + padded
    }
    if (chunks == 0) return null
    val newRiffSize = n - 8
    out[4] = (newRiffSize and 0xff).toByte()
    out[5] = ((newRiffSize ushr 8) and 0xff).toByte()
    out[6] = ((newRiffSize ushr 16) and 0xff).toByte()
    out[7] = ((newRiffSize ushr 24) and 0xff).toByte()
    return out.copyOf(n)
}

/** True when [bytes] is an animated WebP (RIFF/WEBP with VP8X animation flag bit 0x02). */
fun isAnimatedWebp(bytes: ByteArray): Boolean =
    bytes.size >= 21 &&
        bytes.has(0, "RIFF") &&
        bytes.has(8, "WEBP") &&
        bytes.has(12, "VP8X") &&
        (u8(bytes, 20) and 0x02) != 0

/** True when [bytes] is a GIF87a/GIF89a containing more than one image frame. */
fun isAnimatedGif(bytes: ByteArray): Boolean {
    if (bytes.size <= 13 || (!bytes.has(0, "GIF87a") && !bytes.has(0, "GIF89a"))) return false
    var i = 13
    val packed = u8(bytes, 10)
    if (packed and 0x80 != 0) i += 3 shl ((packed and 0x07) + 1)
    var frames = 0
    while (i < bytes.size) {
        when (u8(bytes, i)) {
            0x3B -> return false
            0x2C -> {
                frames++
                if (frames > 1) return true
                if (i + 10 >= bytes.size) return false
                val ip = u8(bytes, i + 9)
                i += 10
                if (ip and 0x80 != 0) i += 3 shl ((ip and 0x07) + 1)
                if (i >= bytes.size) return false
                i++ // LZW minimum code size
                while (i < bytes.size) {
                    val sub = u8(bytes, i)
                    i++
                    if (sub == 0) break
                    i += sub
                }
            }
            0x21 -> {
                if (i + 2 >= bytes.size) return false
                i += 2
                while (i < bytes.size) {
                    val sub = u8(bytes, i)
                    i++
                    if (sub == 0) break
                    i += sub
                }
            }
            else -> return false
        }
    }
    return false
}

/** True when [bytes] is an animated image (GIF87a/GIF89a with >1 frame or animated WebP). */
fun isAnimatedImage(bytes: ByteArray): Boolean =
    isAnimatedWebp(bytes) || isAnimatedGif(bytes)

