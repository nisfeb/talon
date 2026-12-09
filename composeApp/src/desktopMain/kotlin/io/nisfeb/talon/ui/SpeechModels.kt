package io.nisfeb.talon.ui

import io.nisfeb.talon.util.Log
import java.io.File

/**
 * Bundled sherpa-onnx speech models carried in desktop resources under
 * `stt/` (Kroko streaming English ASR) and `tts/` (Piper hfc_male VITS).
 * sherpa-onnx reads models from filesystem paths, so each file is unpacked
 * into Talon's cache directory on first use and refreshed when its size changes.
 */
internal object SpeechModels {
    private const val TAG = "SpeechModels"
    private val FILES = mapOf(
        "stt" to listOf("encoder.onnx", "decoder.onnx", "joiner.onnx", "tokens.txt"),
        "tts" to listOf("voice.onnx", "lexicon.txt", "tokens.txt"),
    )

    private fun resource(path: String) = SpeechModels::class.java.classLoader?.getResource(path)

    /** Whether this desktop build carries the bundled model for [kind] ("stt" or "tts"). */
    fun present(kind: String = "stt"): Boolean =
        FILES[kind]?.all { resource("$kind/$it") != null } == true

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

    /** Directory holding all unpacked Kroko STT model files, or null if unavailable. */
    fun sttDir(): File? = dir("stt")

    /** Directory holding all unpacked Piper TTS model files, or null if unavailable. */
    fun ttsDir(): File? = dir("tts")

    /** Directory holding unpacked files for [kind] ("stt" or "tts"), or null if unavailable. */
    fun dir(kind: String): File? = synchronized(lock) {
        val names = FILES[kind] ?: return null
        val dir = File(cacheDir(), kind)
        runCatching {
            dir.mkdirs()
            for (name in names) {
                val url = resource("$kind/$name") ?: return null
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
            Log.w(TAG, "couldn't unpack $kind model: ${it.message ?: it}")
        }.getOrNull()
    }
}
