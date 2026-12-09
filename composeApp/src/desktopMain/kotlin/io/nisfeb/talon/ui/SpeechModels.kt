package io.nisfeb.talon.ui

import io.nisfeb.talon.util.Log
import java.io.File

/**
 * The Kroko streaming speech-to-text model carried in desktop resources
 * under `stt/` (same model as Android and reins). sherpa-onnx reads models
 * from filesystem paths, so each file is copied to Talon's cache directory
 * on first use and refreshed only when its size changes.
 */
internal object SpeechModels {
    private const val TAG = "SpeechModels"
    private val STT_FILES = listOf("encoder.onnx", "decoder.onnx", "joiner.onnx", "tokens.txt")

    private fun resource(path: String) = SpeechModels::class.java.classLoader?.getResource(path)

    /** Whether this desktop build carries the bundled Kroko STT model. */
    fun present(): Boolean = STT_FILES.all { resource("stt/$it") != null }

    /** Cache directory where bundled model files are unpacked. */
    fun cacheDir(
        os: String = System.getProperty("os.name").orEmpty(),
        env: (String) -> String? = System::getenv,
    ): File {
        val home = System.getProperty("user.home").orEmpty()
        val o = os.lowercase()
        val base = when {
            o.contains("win") -> env("LOCALAPPDATA")?.let { File(it, "talon") } ?: File(home, "AppData/Local/talon")
            o.contains("mac") -> File(home, "Library/Caches/talon")
            else -> File(env("XDG_CACHE_HOME")?.takeIf { it.isNotBlank() } ?: "$home/.cache", "talon")
        }
        return File(base, "voice")
    }

    private val lock = Any()

    /** Directory holding all unpacked Kroko model files, or null if unavailable. */
    fun sttDir(): File? = synchronized(lock) {
        val dir = File(cacheDir(), "stt")
        runCatching {
            dir.mkdirs()
            for (name in STT_FILES) {
                val url = resource("stt/$name") ?: return null
                val conn = url.openConnection()
                val size = conn.contentLengthLong
                val out = File(dir, name)
                if (out.exists() && size >= 0 && out.length() == size) {
                    runCatching { conn.getInputStream().close() }
                    continue
                }
                val part = File(dir, "$name.part")
                conn.getInputStream().use { input ->
                    part.outputStream().use { input.copyTo(it, 1 shl 16) }
                }
                if (!part.renameTo(out)) {
                    out.delete()
                    check(part.renameTo(out)) { "couldn't write $out" }
                }
            }
            dir
        }.onFailure {
            Log.w(TAG, "couldn't unpack stt model: ${it.message ?: it}")
        }.getOrNull()
    }
}
