package io.nisfeb.talon.ui

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Input microphone selector for built-in dictation on desktop hosts.
 * Android and iOS use [Noop] (the mobile OS owns audio routing); the Settings
 * picker is gated behind [isDesktopMicPickerSupported].
 */
interface DesktopMicPicker {
    /** Enumerate available input microphone mixer names off the UI thread. */
    suspend fun listDevices(): List<String>

    /** Apply the preferred mixer name ("" = system default) to dictation capture. */
    fun selectDevice(name: String)

    companion object {
        val Noop: DesktopMicPicker = object : DesktopMicPicker {
            override suspend fun listDevices(): List<String> = emptyList()
            override fun selectDevice(name: String) {}
        }
    }
}

/** Host-supplied [DesktopMicPicker]; defaults to [DesktopMicPicker.Noop] on mobile and tests. */
val LocalDesktopMicPicker = staticCompositionLocalOf<DesktopMicPicker> { DesktopMicPicker.Noop }
