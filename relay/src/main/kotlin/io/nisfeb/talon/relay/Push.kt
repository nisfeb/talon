package io.nisfeb.talon.relay

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.slf4j.LoggerFactory
import java.util.concurrent.TimeUnit

/**
 * UnifiedPush dispatch — plain HTTP POST to the per-device
 * distributor endpoint URL the client supplied at /register time.
 *
 * UnifiedPush in one paragraph: every device has a "distributor"
 * app installed (ntfy, NextPush, Conversations, …) holding one
 * persistent connection to its own server. When the user registers
 * Talon with that distributor, the distributor mints an HTTPS URL
 * (`endpoint`). Anything POSTed to that URL gets routed to Talon
 * on the device. We don't care about the URL's shape — just POST.
 *
 * Payload (hint-only, per the design doc):
 *   {
 *     "event": "new-message",
 *     "patp":  "<ship>",
 *     "whom":  "<conversation>",
 *     "id":    "<event-id>"
 *   }
 *   {
 *     "event": "ring",
 *     "patp":  "<ship>",
 *     "from":  "<caller>",
 *     "id":    "<call-id>"
 *   }
 * The client wakes, posts the local notification, and pulls the
 * actual message body — or the call's SDP — via SSE. Neither message
 * text nor any part of the media negotiation transits the relay or
 * the distributor.
 */
class Push(
    /** Set when APNs VoIP is configured; null keeps the relay running
     *  UnifiedPush-only (iOS devices then get no native ring). */
    private val apns: Apns? = null,
) {

    private val log = LoggerFactory.getLogger("Push")
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    /** Wake the device for an incoming call. Same hint-only contract:
     *  the caller's @p and the call id are all that travel — the SDP
     *  and fingerprint stay on the ship's own channel. */
    fun sendRing(
        endpoint: String,
        patp: String,
        from: String,
        callId: String,
        platform: String = "",
    ) {
        val body = buildString {
            append("""{"event":"ring","patp":"""")
            append(escape(patp))
            append("""","from":"""")
            append(escape(from))
            append("""","id":"""")
            append(escape(callId))
            append("\"}")
        }
        if (platform == IOS_VOIP || platform == IOS) {
            // iOS: a VoIP push (the PushKit token) that wakes the
            // killed app to report the call to CallKit.
            val a = apns ?: run {
                log.warn("ios ring but APNs not configured; dropping")
                return
            }
            val voip = iosVoipToken(endpoint) ?: return
            a.sendVoip(voip, body, expirationSecs = RING_TTL_SECS)
            return
        }
        // A ring is worthless once the caller has given up, so it is
        // urgent and short-lived: better to drop it than deliver it
        // into an empty room ten minutes later.
        post(endpoint, body, urgency = "high", ttlSecs = RING_TTL_SECS)
    }

    /** Un-ring the device: the caller hung up, or another of the
     *  user's clients answered. Same urgency/TTL treatment as the
     *  ring itself — a cancel is worthless late, better dropped than
     *  delivered to a phone that stopped ringing minutes ago. */
    fun sendRingCancel(
        endpoint: String,
        patp: String,
        callId: String,
        platform: String = "",
        /** "hangup": the caller gave up — a missed call. "answered":
         *  another of the user's clients took it — not one. */
        reason: String = "hangup",
    ) {
        val body = buildString {
            append("""{"event":"ring-cancel","patp":"""")
            append(escape(patp))
            append("""","id":"""")
            append(escape(callId))
            append("""","reason":"""")
            append(escape(reason))
            append("\"}")
        }
        if (platform == IOS_VOIP || platform == IOS) {
            val voip = iosVoipToken(endpoint) ?: return
            apns?.sendVoip(voip, body, expirationSecs = RING_TTL_SECS)
            return
        }
        post(endpoint, body, urgency = "high", ttlSecs = RING_TTL_SECS)
    }

    fun send(
        endpoint: String,
        patp: String,
        whom: String,
        postId: String,
        platform: String = "",
        /** Who wrote it and what they wrote, for a system-rendered
         *  alert. The Android data push renders its own and ignores
         *  them. */
        author: String? = null,
        preview: String? = null,
        /** A reply's parent post: the Android receiver opens the thread with it. */
        parent: String? = null,
        /** An iPhone's app-icon count ([Db.nextBadge]); null for none. */
        badge: Int? = null,
        /** Resolved display name for [author], when known from %contacts. */
        title: String? = null,
        /** Sender HTTPS avatar URL for rich iOS alerts. */
        avatar: String? = null,
    ) {
        // Every iOS drop is said: they were silent, and a week of the
        // relay's log held no alert sent to an iPhone and no sign why.
        if (platform == IOS_VOIP) {
            // A VoIP push must trigger a call; Apple forbids using it
            // for a message. A device registered before alerts existed
            // has no alert token; it re-registers to get them.
            log.warn("message for $patp dropped: an ios-voip device has no alert token")
            return
        }
        if (platform == IOS) {
            val alert = iosAlertToken(endpoint) ?: run {
                log.warn("message for $patp dropped: the iPhone registered without an alert token")
                return
            }
            val a = apns ?: run {
                log.warn("message for $patp dropped: APNs not configured")
                return
            }
            a.sendAlert(
                token = alert,
                title = title?.takeIf { it.isNotBlank() } ?: author ?: patp,
                body = preview?.takeIf { it.isNotBlank() } ?: "New message",
                patp = patp,
                whom = whom,
                postId = postId,
                parent = parent,
                badge = badge,
                author = author,
                avatar = avatar,
            )
            return
        }
        // Hand-rolled JSON to avoid pulling kotlinx-serialization
        // through Push's hot path. The fields are all server-
        // controlled: patp matches `~[a-z0-9-]+`, whom is one of
        // {ship-patp, club-id (0v…), nest path}, and postId is the
        // globally-unique `<author>/<128-bit-id>` from the activity
        // event's dm-post.key.id (or chan-post / club-post equivalent).
        // Quote-escape on whom is defensive for the nest case which
        // can carry slashes; postId carries a forward slash by design
        // so it's escaped too.
        val body = buildString {
            append("""{"event":"new-message","patp":"""")
            append(escape(patp))
            append("""","whom":"""")
            append(escape(whom))
            append("""","id":"""")
            append(escape(postId))
            if (parent != null) {
                append("""","parent":"""")
                append(escape(parent))
            }
            append("\"}")
        }
        post(endpoint, body)
    }

    /**
     * [whom] was read to the end on some client: the device takes back
     * its notifications for it. Android only: an iOS alert stays until
     * the app can be woken to clear it, which needs a handler it lacks.
     */
    fun sendRead(endpoint: String, patp: String, whom: String, platform: String = "") {
        if (platform == IOS || platform == IOS_VOIP) return
        post(endpoint, readBody(patp, whom))
    }

    /**
     * @param urgency RFC 8030 urgency. A push server may batch or defer
     *   anything below "high" to save the device's battery, which is
     *   right for a message and fatal for a ring: the notification
     *   carries a 45s timeout, so a ring delivered late shows nothing
     *   at all. Distributors backed by a real WebPush service honour
     *   this; ntfy holds a socket open and never needed it, which is
     *   why the gap only appears on some distributors.
     * @param ttlSecs how long the server may hold it for a device that
     *   is offline. RFC 8030 makes TTL mandatory, and we were sending
     *   none — a ring worth nothing after a minute was being retained
     *   on the server's default, which is hours.
     */
    private fun post(
        endpoint: String,
        body: String,
        urgency: String = "normal",
        ttlSecs: Int = 86_400,
    ) {
        val req = Request.Builder()
            .url(endpoint)
            .header("TTL", ttlSecs.toString())
            .header("Urgency", urgency)
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
        try {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    // 410 Gone = UnifiedPush "endpoint expired,
                    // device must re-register." Surface the code so
                    // the caller can decide whether to mark the row
                    // expired; we don't side-effect from here.
                    log.warn("push HTTP ${resp.code} → ${endpoint.take(64)}…")
                }
            }
        } catch (e: Throwable) {
            // One bad endpoint shouldn't kill the SSE consumer for
            // every other user on the same ship.
            log.warn("push failed → ${endpoint.take(64)}…: ${e.message}")
        }
    }

    internal fun readBody(patp: String, whom: String): String =
        """{"event":"read","patp":"${escape(patp)}","whom":"${escape(whom)}"}"""

    private fun escape(s: String): String = jsonEscape(s)

    companion object {
        private val JSON_MEDIA = "application/json".toMediaType()

        /** Slightly over the client's 45s ring timeout. */
        private const val RING_TTL_SECS = 60

        /** [platform] value marking a device that takes APNs VoIP
         *  pushes (its push_endpoint is the PushKit token). */
        const val IOS_VOIP = "ios-voip"

        /** One registration, two APNs tokens: "<voip>|<alert>". The
         *  alert half is empty when notification permission was
         *  refused, so calls still ring. */
        const val IOS = "ios"

        fun iosVoipToken(endpoint: String): String? =
            endpoint.substringBefore('|').takeIf { it.isNotBlank() }

        fun iosAlertToken(endpoint: String): String? =
            endpoint.substringAfter('|', "").takeIf { it.isNotBlank() }
    }
}
