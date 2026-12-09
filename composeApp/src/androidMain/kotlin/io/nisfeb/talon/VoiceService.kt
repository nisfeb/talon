package io.nisfeb.talon

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.nisfeb.talon.util.Log

/**
 * Keeps hands-free voice mode working with the screen off: Android allows
 * background microphone access only under a foreground service of type
 * `microphone` started from the foreground, and keeps the CPU awake via a
 * partial wake lock. Ported from Reins.
 */
class VoiceService : Service() {
    private var lock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Notifications.ensureChannel(this)
        val up = runCatching {
            ServiceCompat.startForeground(
                this,
                ONGOING_ID,
                ongoing(this),
                if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0,
            )
        }.onFailure {
            Log.w(TAG, "hands-free couldn't start microphone FGS: ${it.message ?: it}")
        }.isSuccess
        if (!up) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (lock == null) {
            lock = getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "talon:hands-free")
                ?.apply { setReferenceCounted(false); acquire() }
        }
        Log.i(TAG, "hands-free background microphone service running")
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        lock?.let { runCatching { if (it.isHeld) it.release() } }
        lock = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "VoiceService"
        private const val ONGOING_ID = 9042

        private fun ongoing(ctx: Context): Notification {
            val open = PendingIntent.getActivity(
                ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
            )
            return NotificationCompat.Builder(ctx, Notifications.CHANNEL_DICTATING)
                .setSmallIcon(R.drawable.ic_talon_mark)
                .setContentTitle("Groundwire: hands-free on")
                .setContentText("Listening for your headset, screen on or off")
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(open)
                .build()
        }

        /** Start or stop [VoiceService] for hands-free [on]; returns whether it is now running. */
        fun sync(ctx: Context, on: Boolean, up: Boolean): Boolean {
            if (!on) {
                if (up) ctx.stopService(Intent(ctx, VoiceService::class.java))
                return false
            }
            if (up) return true
            if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                return false
            }
            return runCatching {
                ContextCompat.startForegroundService(ctx, Intent(ctx, VoiceService::class.java))
            }.isSuccess
        }
    }
}
