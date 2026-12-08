package io.nisfeb.talon.util

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

actual fun extractZipEntries(
    bytes: ByteArray,
    maxEntries: Int,
    maxEntryBytes: Int,
    maxTotalBytes: Int,
): List<Pair<String, ByteArray>> {
    val out = mutableListOf<Pair<String, ByteArray>>()
    var examined = 0
    var cumulative = 0
    ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
        var entry = zis.nextEntry
        while (entry != null && examined < maxEntries && cumulative < maxTotalBytes) {
            examined++
            if (!entry.isDirectory) {
                val name = entry.name.substringAfterLast('/')
                if (name.isNotBlank() && !name.startsWith("._") && !entry.name.startsWith("__MACOSX/")) {
                    val buf = ByteArrayOutputStream()
                    val chunk = ByteArray(8192)
                    var total = 0
                    var oversized = false
                    while (true) {
                        val n = zis.read(chunk)
                        if (n <= 0) break
                        total += n
                        if (total > maxEntryBytes || cumulative + total > maxTotalBytes) {
                            oversized = true
                            break
                        }
                        buf.write(chunk, 0, n)
                    }
                    if (!oversized && total > 0) {
                        cumulative += total
                        out += name to buf.toByteArray()
                    }
                }
            }
            zis.closeEntry()
            entry = zis.nextEntry
        }
    }
    return out
}
