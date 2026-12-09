package io.nisfeb.talon

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.meta.wearable.dat.camera.addCamera
import com.meta.wearable.dat.camera.types.PhotoData
import com.meta.wearable.dat.camera.types.StreamConfiguration
import com.meta.wearable.dat.camera.types.StreamState
import com.meta.wearable.dat.camera.types.VideoQuality
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.selectors.AutoDeviceSelector
import com.meta.wearable.dat.core.session.DeviceSessionState
import com.meta.wearable.dat.core.types.DeviceSessionError
import com.meta.wearable.dat.core.types.Permission
import com.meta.wearable.dat.core.types.PermissionStatus
import com.meta.wearable.dat.core.types.RegistrationState
import io.nisfeb.talon.ui.GlassesCamera
import io.nisfeb.talon.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream

private class GlassesError(message: String) : Exception(message)

private fun fail(why: String): Nothing = throw GlassesError(why)

/**
 * The camera on Ray-Ban Meta glasses via Meta's Wearables Device Access
 * Toolkit and the Meta AI app (ported from Reins). Created with [activity]
 * before it starts so its permission prompts register as activity results.
 *
 * Each picture runs a short compressed stream session and captures a still,
 * rotating it upright from EXIF before returning JPEG bytes.
 */
class MetaGlasses(private val activity: ComponentActivity) : GlassesCamera {
    private var nearbyAnswer: CompletableDeferred<Boolean>? = null
    private val nearby = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        nearbyAnswer?.complete(it)
    }
    private var cameraAnswer: CompletableDeferred<Boolean>? = null
    private val cameraAsk = activity.registerForActivityResult(Wearables.RequestPermissionContract()) { r ->
        cameraAnswer?.complete(r.getOrNull() == PermissionStatus.Granted)
    }
    private val one = Mutex()
    // Constructed lazily after Wearables.initialize() so launch never crashes.
    private val selector by lazy { AutoDeviceSelector() }

    override val available: Boolean
        get() = META_AI.any { pkg ->
            runCatching { activity.packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)
        }

    override suspend fun capture(interactive: Boolean): Result<ByteArray> = one.withLock {
        runCatching {
            withContext(Dispatchers.Main) {
                ready(interactive)
                shoot(interactive)
            }
        }.onFailure {
            if (it is CancellationException) throw it
            if (it !is GlassesError) Log.w(TAG, "capture failed", it)
            else Log.w(TAG, "capture: ${it.message}")
        }.recoverCatching {
            if (it is GlassesError) throw it else fail(it.message ?: "the glasses didn't answer")
        }
    }

    private suspend fun ready(interactive: Boolean) {
        if (Build.VERSION.SDK_INT >= 31 &&
            activity.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            if (!interactive) fail("Groundwire needs the Nearby devices permission first, from the glasses button")
            val answer = CompletableDeferred<Boolean>().also { nearbyAnswer = it }
            nearby.launch(Manifest.permission.BLUETOOTH_CONNECT)
            if (!answer.await()) fail("Groundwire can't reach the glasses without the Nearby devices permission")
        }
        start(activity)
        val seen = withTimeoutOrNull(5_000) {
            Wearables.registrationState.first { it == RegistrationState.REGISTERED || it == RegistrationState.AVAILABLE }
        }
        Log.i(TAG, "registration $seen")
        if (seen == null) fail("Meta AI can't be reached; is Developer Mode on in Meta AI?")
        if (seen != RegistrationState.REGISTERED) {
            if (!interactive) fail("Groundwire isn't connected to Meta AI yet; use the glasses button once")
            Wearables.startRegistration(activity)
            withTimeoutOrNull(180_000) { Wearables.registrationState.first { it == RegistrationState.REGISTERED } }
                ?: fail("Groundwire wasn't connected to Meta AI")
        }
        val granted = Wearables.checkPermissionStatus(Permission.CAMERA).getOrNull()
        Log.i(TAG, "camera permission ${granted ?: "unknown"}")
        if (granted == PermissionStatus.Denied) {
            if (!interactive) fail("Groundwire doesn't have the glasses camera yet; use the glasses button once")
            val answer = CompletableDeferred<Boolean>().also { cameraAnswer = it }
            cameraAsk.launch(Permission.CAMERA)
            if (!answer.await()) fail("the glasses camera wasn't allowed")
        }
    }

    private suspend fun shoot(interactive: Boolean): ByteArray = coroutineScope {
        val device = withTimeoutOrNull(DEVICE_MS) { selector.activeDeviceFlow().first { it != null } }
        Log.i(TAG, "device ${device ?: "none"}; known ${Wearables.devices.value.size}")
        if (device == null) fail("no glasses on Meta AI's link; are they on, out of the case and connected in Meta AI?")
        val session = Wearables.createSession(selector)
            .fold({ it }, { e, _ -> refused(e, interactive) })
        val errors = mutableListOf<DeviceSessionError>()
        val heard = launch { session.errors.collect { errors.add(it); Log.w(TAG, "session error $it") } }
        val states = launch { session.state.collect { Log.i(TAG, "session $it") } }
        try {
            session.start()
            val up = withTimeoutOrNull(STEP_MS) {
                session.state.first { it == DeviceSessionState.STARTED || it == DeviceSessionState.STOPPED }
            }
            if (up != DeviceSessionState.STARTED) {
                errors.firstOrNull()?.let { refused(it, interactive) }
                fail("the glasses didn't start a session (${session.state.value})")
            }
            val camera = session.addCamera(StreamConfiguration(videoQuality = VideoQuality.HIGH, compressVideo = true))
                .fold({ it }, { e, _ -> refused(e, interactive) })
            try {
                val stream = camera.stream
                val streamStates = launch { stream.state.collect { Log.i(TAG, "stream $it") } }
                try {
                    stream.start().errorOrNull()?.let { fail("the glasses camera wouldn't start: ${it.description}") }
                    val live = withTimeoutOrNull(STEP_MS) {
                        stream.state.first { it == StreamState.STREAMING || it == StreamState.STOPPED || it == StreamState.CLOSED }
                    }
                    if (live != StreamState.STREAMING) {
                        errors.firstOrNull()?.let { refused(it, interactive) }
                        fail("the glasses camera didn't start (${stream.state.value})")
                    }
                    val taken = withTimeoutOrNull(STEP_MS) { stream.capturePhoto() } ?: fail("the picture didn't arrive")
                    val photo = taken.fold({ it }, { e, _ -> fail("the picture failed: ${e.description}") })
                    withContext(Dispatchers.Default) { jpeg(photo) } ?: fail("the picture couldn't be read")
                } finally {
                    streamStates.cancel()
                }
            } finally {
                runCatching { camera.stop() }
            }
        } finally {
            runCatching { session.stop() }
            heard.cancel()
            states.cancel()
        }
    }

    private fun refused(e: DeviceSessionError, interactive: Boolean): Nothing {
        if (e != DeviceSessionError.DAT_APP_ON_THE_GLASSES_UPDATE_REQUIRED) fail(said(e))
        if (!interactive) fail("the app on the glasses needs an update; use the glasses button on the screen")
        Wearables.openDATGlassesAppUpdate(activity).fold(
            { fail("opening Meta AI to update the app on the glasses; take the picture again once it's done") },
            { n, _ -> Log.w(TAG, "couldn't open glasses app update: $n"); fail(said(e)) },
        )
    }

    companion object {
        private const val TAG = "MetaGlasses"
        private const val STEP_MS = 20_000L
        private const val DEVICE_MS = 10_000L
        private val META_AI = listOf("com.facebook.stella", "com.facebook.stella_debug")
        private var started = false

        private fun said(e: DeviceSessionError): String = when (e) {
            DeviceSessionError.DAT_APP_ON_THE_GLASSES_UPDATE_REQUIRED ->
                "the app on the glasses needs an update, apart from their firmware; Meta AI wouldn't open it, so try the glasses button again"
            DeviceSessionError.NO_ELIGIBLE_DEVICE -> "no glasses on Meta AI's link; are they on and connected?"
            DeviceSessionError.DEVICE_DISCONNECTED -> "the glasses disconnected"
            DeviceSessionError.NOT_REGISTERED -> "Groundwire isn't connected to Meta AI; use the glasses button again"
            DeviceSessionError.CAPABILITY_DENIED -> "the glasses camera isn't allowed for Groundwire in Meta AI"
            DeviceSessionError.SESSION_ALREADY_EXISTS -> "another app is using the glasses"
            DeviceSessionError.INSUFFICIENT_SDK_VERSION -> "Meta AI or the glasses are too old; update them"
            DeviceSessionError.THERMAL_CRITICAL, DeviceSessionError.THERMAL_EMERGENCY -> "the glasses are too hot"
            DeviceSessionError.BATTERY_CRITICAL, DeviceSessionError.PEAK_POWER_SHUTDOWN -> "the glasses' battery is too low"
            else -> "the glasses refused: $e"
        }

        private fun start(activity: Activity) {
            if (started) return
            Wearables.initialize(activity.applicationContext)
                .errorOrNull()?.let { fail("Meta's glasses toolkit didn't start: ${it.description}") }
            started = true
        }

        private fun jpeg(photo: PhotoData): ByteArray? {
            val bmp: Bitmap
            var turn = 0
            when (photo) {
                is PhotoData.Bitmap -> bmp = photo.bitmap
                is PhotoData.HEIC -> {
                    val buf = photo.data.duplicate().apply { rewind() }
                    val bytes = ByteArray(buf.remaining()).also { buf.get(it) }
                    bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
                    val o = runCatching {
                        ExifInterface(bytes.inputStream()).getAttributeInt(
                            ExifInterface.TAG_ORIENTATION,
                            ExifInterface.ORIENTATION_NORMAL,
                        )
                    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
                    turn = when (o) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> 90
                        ExifInterface.ORIENTATION_ROTATE_180 -> 180
                        ExifInterface.ORIENTATION_ROTATE_270 -> 270
                        else -> 0
                    }
                }
            }
            val upright = if (turn == 0) bmp
            else Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(turn.toFloat()) }, true)
            return ByteArrayOutputStream().also { upright.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
        }
    }
}

/**
 * Where Meta AI returns after registration or camera permission approval:
 * brings the running Groundwire activity forward and finishes.
 */
class GlassesReturnActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
        )
        finish()
    }
}
