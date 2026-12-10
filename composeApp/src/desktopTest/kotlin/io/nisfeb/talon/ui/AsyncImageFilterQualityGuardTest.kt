package io.nisfeb.talon.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Every `AsyncImage(...)` in app code must pass an explicit `filterQuality` of
 * `Medium` or `High` (never omitting it to fall back on `FilterQuality.Low`,
 * and never passing `None` or `Low`). Alongside `SmoothSkiaImageDecoder` and
 * `SmoothPngDecoder`, this prevents aliased / jagged group icons, avatars,
 * posted photos, and stickers from slipping back in.
 */
class AsyncImageFilterQualityGuardTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }

    private val asyncImageCall = Regex("""\bAsyncImage\s*\(""")
    private val goodQuality = Regex("""filterQuality\s*=\s*(?:androidx\.compose\.ui\.graphics\.)?FilterQuality\.(Medium|High)\b""")

    @Test
    fun `every AsyncImage call in app code specifies Medium or High filterQuality`() {
        val bad = mutableListOf<String>()
        val sourceSets = listOf("commonMain", "androidMain", "desktopMain", "iosMain", "skikoMain")
        for (set in sourceSets) {
            val dir = File(root, "composeApp/src/$set")
            if (!dir.exists()) continue
            for (file in dir.walkTopDown().filter { it.isFile && it.extension == "kt" }) {
                val text = file.readText()
                for (match in asyncImageCall.findAll(text)) {
                    val callSlice = extractBalancedCall(text, match.range.last)
                    if (!goodQuality.containsMatchIn(callSlice)) {
                        val line = text.substring(0, match.range.first).count { it == '\n' } + 1
                        bad += "${file.relativeTo(root).path}:$line"
                    }
                }
            }
        }
        assertTrue(
            bad.isEmpty(),
            "AsyncImage call(s) missing filterQuality = FilterQuality.Medium or High: $bad",
        )
    }

    private fun extractBalancedCall(text: String, openParenIndex: Int): String {
        var depth = 0
        var i = openParenIndex
        while (i < text.length) {
            when (text[i]) {
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) return text.substring(openParenIndex, i + 1)
                }
            }
            i++
        }
        return text.substring(openParenIndex)
    }
}
