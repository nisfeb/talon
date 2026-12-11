package io.nisfeb.talon.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Desktop [DesktopMicPicker] backed by Java Sound mixers and [DesktopMic]. */
object JavaSoundMicPicker : DesktopMicPicker {
    override suspend fun listDevices(): List<String> = withContext(Dispatchers.IO) {
        listDesktopMicrophones()
    }

    override fun selectDevice(name: String) {
        DesktopMic.preferredDevice = name.trim()
    }
}
