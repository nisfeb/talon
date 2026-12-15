package io.nisfeb.talon.call

import io.nisfeb.talon.util.ioDispatcher
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path.Companion.toPath
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask

// iOS calls are held; no recording backend.
actual suspend fun saveWavFile(bytes: ByteArray, name: String): String? = null

/**
 * Into Documents/Groundwire, which the Files app shows under Groundwire.
 * Kept in a subfolder rather than top-level Documents so saved mail
 * attachments cannot collide with legacy Documents/<name> migrations in
 * IosFiles, createAppDatabase, or IosShipDataEraser.
 */
actual suspend fun saveFile(bytes: ByteArray, name: String, extension: String, mime: String): String? =
    withContext(ioDispatcher) {
        runCatching {
            val docs = NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, true).first() as String
            val target = iosSaveTargetPath(docs, name, extension).toPath()
            target.parent?.let { FileSystem.SYSTEM.createDirectories(it) }
            FileSystem.SYSTEM.write(target) { write(bytes) }
            IOS_SAVE_LOCATION_LABEL
        }.getOrNull()
    }
