package io.nisfeb.talon.notify

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.readRawBytes
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

/**
 * Loads and circular-crops sender profile avatars for Android
 * notifications. Cached on disk by SHA-256 of the HTTPS URL with a
 * short ETag revalidation window so any avatar change in the app or on
 * Urbit shows up on the very next notification.
 */
internal object NotificationAvatars {

    private const val MAX_BYTES = 5 * 1024 * 1024
    private const val TARGET_PX = 192
    private const val REVALIDATE_MS = 10L * 60L * 1000L
    private const val FETCH_TIMEOUT_MS = 3_000L
    private const val MAX_CACHED_FILES = 64

    suspend fun load(context: Context, http: HttpClient, url: String?): Bitmap? {
        val clean = url?.trim()?.takeIf { it.startsWith("https://") && it.length <= 2048 }
            ?: return null
        return withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "notif-avatars").apply { mkdirs() }
            val key = sha256Hex(clean)
            val dataFile = File(dir, "$key.png")
            val etagFile = File(dir, "$key.etag")

            val cachedBytes = if (dataFile.isFile) runCatching { dataFile.readBytes() }.getOrNull() else null
            if (cachedBytes != null && System.currentTimeMillis() - dataFile.lastModified() < REVALIDATE_MS) {
                return@withContext BitmapFactory.decodeByteArray(cachedBytes, 0, cachedBytes.size)
            }

            val etag = if (etagFile.isFile && cachedBytes != null) {
                runCatching { etagFile.readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
            } else null

            val fetched = withTimeoutOrNull(FETCH_TIMEOUT_MS) {
                runCatching {
                    val resp = http.get(clean) {
                        if (etag != null) header(HttpHeaders.IfNoneMatch, etag)
                    }
                    when {
                        resp.status == HttpStatusCode.NotModified && cachedBytes != null -> {
                            dataFile.setLastModified(System.currentTimeMillis())
                            cachedBytes
                        }
                        resp.status.isSuccess() -> {
                            val raw = resp.readRawBytes()
                            if (raw.isEmpty() || raw.size > MAX_BYTES) return@runCatching null
                            val circle = decodeCircular(raw, TARGET_PX) ?: return@runCatching null
                            val out = ByteArrayOutputStream()
                            if (!circle.compress(Bitmap.CompressFormat.PNG, 100, out)) return@runCatching null
                            val png = out.toByteArray()
                            val tmp = File(dir, "$key.tmp")
                            tmp.writeBytes(png)
                            tmp.renameTo(dataFile)
                            resp.headers[HttpHeaders.ETag]?.let { runCatching { etagFile.writeText(it) } }
                            prune(dir)
                            png
                        }
                        else -> null
                    }
                }.getOrNull()
            }

            val finalBytes = fetched ?: cachedBytes ?: return@withContext null
            BitmapFactory.decodeByteArray(finalBytes, 0, finalBytes.size)
        }
    }

    private fun decodeCircular(raw: ByteArray, sizePx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null

        var sample = 1
        while ((w / sample) > sizePx * 2 && (h / sample) > sizePx * 2) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(
            raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: return null

        val minSide = minOf(decoded.width, decoded.height)
        val left = (decoded.width - minSide) / 2
        val top = (decoded.height - minSide) / 2
        val src = Rect(left, top, left + minSide, top + minSide)
        val dst = RectF(0f, 0f, sizePx.toFloat(), sizePx.toFloat())

        val output = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawOval(dst, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(decoded, src, dst, paint)
        decoded.recycle()
        return output
    }

    private fun prune(dir: File) {
        val pngs = dir.listFiles { f -> f.isFile && f.name.endsWith(".png") } ?: return
        if (pngs.size <= MAX_CACHED_FILES) return
        pngs.sortBy { it.lastModified() }
        for (old in pngs.take(pngs.size - MAX_CACHED_FILES)) {
            old.delete()
            File(dir, old.name.removeSuffix(".png") + ".etag").delete()
        }
    }

    private fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
