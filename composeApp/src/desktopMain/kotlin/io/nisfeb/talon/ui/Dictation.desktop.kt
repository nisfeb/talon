package io.nisfeb.talon.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect

// Shared per-process so the Kroko model stays warm across screens.
private val desktopDictation by lazy { BuiltInDictation() }

/** Desktop built-in offline speech-to-text (sherpa-onnx + Kroko). */
@Composable
actual fun rememberDictationEngine(): Dictation? {
    val engine = desktopDictation
    DisposableEffect(engine) {
        onDispose { engine.cancel() }
    }
    return engine
}

/** No quick dictation on desktop ([isQuickDictationSupported]). */
@Composable
actual fun QuickDictationButtons() {}
