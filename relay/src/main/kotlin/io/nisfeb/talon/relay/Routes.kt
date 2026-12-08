package io.nisfeb.talon.relay

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.slf4j.LoggerFactory

@Serializable
data class RegisterRequest(
    /** "unifiedpush" today; reserved for future transports
     *  (e.g. desktop webhook). Stored alongside the endpoint so a
     *  future Push.kt can switch on it. */
    val platform: String,
    /** UnifiedPush distributor endpoint URL the device's local
     *  distributor (ntfy, NextPush, etc.) handed it after registering.
     *  The relay treats this as an opaque HTTPS URL — POST a JSON
     *  body and the distributor routes it to the right device. */
    val pushEndpoint: String,
    /** Device id minted by the client on first registration. Caller
     *  reuses it on re-registration to update the push endpoint
     *  without creating a new row. Empty string = mint one. */
    val deviceId: String,
    /** Ship base URL, e.g. "https://my-ship.example.com" or the LAN
     *  IP you point Talon at. */
    val shipUrl: String,
    /** Ship patp with leading ~. */
    val patp: String,
    /** Plaintext +code. The relay logs in to derive the urbauth
     *  cookie, then encrypts the cookie for storage. The +code
     *  itself is NOT persisted past the login call. */
    val code: String,
)

/** POST /devices/{id}/caps: an app saying, after registering, what it understands. */
@Serializable
data class CapsRequest(val caps: List<String> = emptyList())

@Serializable
data class EndpointRequest(val pushEndpoint: String = "")

/**
 * The relay's JSON: Ktor's own settings, but a field it does not know
 * is ignored rather than refused, so an app newer than the relay can
 * still register.
 */
val RelayJson = kotlinx.serialization.json.Json(io.ktor.serialization.kotlinx.json.DefaultJson) { ignoreUnknownKeys = true }

@Serializable
data class RegisterResponse(
    val deviceId: String,
    val ok: Boolean,
    val error: String? = null,
)

@Serializable
data class BadgeRequest(val count: Int? = null)

@Serializable
data class HealthResponse(
    val ok: Boolean,
    val ships: Int,
    val message: String? = null,
)

fun Application.installRoutes(
    db: Db,
    pool: ConnectionPool,
    masterSecret: String,
    httpClient: OkHttpClient,
    /** Null without APNs configured: the gateway routes answer 503. */
    gateway: Gateway? = null,
    /** Null without TELEGRAM_BOT_TOKEN configured: sticker proxy routes answer 503. */
    telegramStickers: TelegramStickerProxy? = null,
    /** Set true only when behind a reverse proxy that appends client IPs to X-Forwarded-For. */
    trustProxy: Boolean = false,
) {
    val log = LoggerFactory.getLogger("Routes")
    install(ContentNegotiation) { json(RelayJson) }
    install(StatusPages) {
        exception<Throwable> { call, cause ->
            log.error("unhandled error: ${cause.message}", cause)
            call.respond(HttpStatusCode.InternalServerError, mapOf("error" to (cause.message ?: "error")))
        }
    }

    routing {
        get("/") {
            call.respond(mapOf("relay" to "talon", "status" to "ok"))
        }

        post("/register") {
            val req = call.receive<RegisterRequest>()
            // Validate shape before attempting login.
            if (!req.patp.startsWith("~") || req.shipUrl.isBlank() ||
                req.code.isBlank() || req.pushEndpoint.isBlank()
            ) {
                call.respond(
                    HttpStatusCode.BadRequest,
                    RegisterResponse(deviceId = "", ok = false, error = "missing fields"),
                )
                return@post
            }
            // 1. Login to ship to derive the urbauth cookie.
            val cookie = loginToShip(httpClient, req.shipUrl, req.code) ?: run {
                call.respond(
                    HttpStatusCode.Unauthorized,
                    RegisterResponse(deviceId = "", ok = false, error = "ship login failed"),
                )
                return@post
            }
            // 2. Mint or reuse the device id.
            val deviceId = req.deviceId.ifBlank { newDeviceId() }
            db.upsertDevice(deviceId, req.pushEndpoint, req.platform)
            // 3. Encrypt + persist the cookie.
            val sealed = Crypto.seal(cookie, masterSecret)
            db.upsertShip(deviceId, req.patp, req.shipUrl, sealed)
            // 4. Spin up the SSE consumer.
            db.shipsForDevice(deviceId).firstOrNull { it.patp == req.patp }
                ?.let { pool.ensureRunning(it) }

            call.respond(RegisterResponse(deviceId = deviceId, ok = true))
        }

        // The Apple hop for an iPhone its own ship pushes to ([Gateway]).
        post("/gateway/devices") {
            val g = gateway ?: return@post call.respond(HttpStatusCode.ServiceUnavailable)
            val req = runCatching { call.receive<GatewayEnroll>() }.getOrNull()
                ?: return@post call.respond(HttpStatusCode.BadRequest)
            val (code, dev) = g.enroll(req)
            if (dev != null) call.respond(dev) else call.respond(HttpStatusCode.fromValue(code))
        }

        post("/gateway/push") {
            val g = gateway ?: return@post call.respond(HttpStatusCode.ServiceUnavailable)
            val req = runCatching { call.receive<GatewayPush>() }.getOrNull()
                ?: return@post call.respond(HttpStatusCode.BadRequest)
            call.respond(HttpStatusCode.fromValue(g.push(req)))
        }

        post("/gateway/badge") {
            val g = gateway ?: return@post call.respond(HttpStatusCode.ServiceUnavailable)
            val req = runCatching { call.receive<GatewayBadge>() }.getOrNull()
                ?: return@post call.respond(HttpStatusCode.BadRequest)
            call.respond(HttpStatusCode.fromValue(g.badge(req)))
        }

        // An iPhone's app-icon count from the app while it is open, null
        // for badges off; each alert adds one until the next ([Db.nextBadge]).
        post("/devices/{deviceId}/badge") {
            val id = call.parameters["deviceId"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            val req = runCatching { call.receive<BadgeRequest>() }.getOrNull()
                ?: return@post call.respond(HttpStatusCode.BadRequest)
            if (req.count != null && req.count !in 0..99_999) return@post call.respond(HttpStatusCode.BadRequest)
            call.respond(if (db.setBadge(Db.DEVICES, id, req.count)) HttpStatusCode.NoContent else HttpStatusCode.NotFound)
        }

        delete("/devices/{deviceId}") {
            val id = call.parameters["deviceId"] ?: return@delete call.respond(HttpStatusCode.BadRequest)
            for (row in db.shipsForDevice(id)) pool.stopRow(row.rowId)
            db.deleteDevice(id)
            // Said, so a phone that moved to its ship's own push does not
            // read as a lost registration (a user's report, 2026-10-08).
            // The id is the app's secret: only its start is logged.
            log.info("device ${id.take(6)}… removed: ${removalReason(call.request.queryParameters["reason"])}")
            call.respond(HttpStatusCode.NoContent)
        }

        // The device id is the app's own secret here, as for its deletion
        // and its health: it may say what it understands without its +code.
        post("/devices/{deviceId}/caps") {
            val id = call.parameters["deviceId"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            val req = call.receive<CapsRequest>()
            if (db.setCaps(id, req.caps)) call.respond(HttpStatusCode.NoContent)
            else call.respond(HttpStatusCode.NotFound)
        }

        // Its tokens, the same way: an iPhone's alert token comes from the
        // owner's yes to iOS's prompt, which can come after registering,
        // and every message to it was dropped until the +code was typed
        // again.
        post("/devices/{deviceId}/endpoint") {
            val id = call.parameters["deviceId"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            val req = call.receive<EndpointRequest>()
            if (req.pushEndpoint.isBlank()) return@post call.respond(HttpStatusCode.BadRequest)
            if (db.setEndpoint(id, req.pushEndpoint)) call.respond(HttpStatusCode.NoContent)
            else call.respond(HttpStatusCode.NotFound)
        }

        get("/health/{deviceId}") {
            val id = call.parameters["deviceId"] ?: return@get call.respond(HttpStatusCode.BadRequest)
            val ships = db.shipsForDevice(id)
            call.respond(HealthResponse(ok = true, ships = ships.size))
        }

        // Optional read-only Telegram sticker pack proxy (enabled when TELEGRAM_BOT_TOKEN is set).
        // Only trust X-Forwarded-For when RELAY_TRUST_PROXY=true, and take the rightmost
        // hop appended by the reverse proxy rather than the client-spoofable first entry.
        fun clientIpForRateLimit(call: io.ktor.server.application.ApplicationCall): String {
            if (trustProxy) {
                val xff = call.request.headers["X-Forwarded-For"]
                    ?.split(',')
                    ?.map { it.trim() }
                    ?.lastOrNull { it.isNotEmpty() }
                if (xff != null) return xff
            }
            return call.request.local.remoteAddress
        }

        get("/stickers/telegram/{setName}") {
            val proxy = telegramStickers ?: return@get call.respond(
                HttpStatusCode.ServiceUnavailable,
                mapOf("error" to "telegram sticker proxy not configured"),
            )
            val setName = call.parameters["setName"] ?: return@get call.respond(HttpStatusCode.BadRequest)
            val clientIp = clientIpForRateLimit(call)
            when (val res = proxy.getStickerSet(setName, clientIp)) {
                is ProxyResult.Ok -> call.respond(res.value)
                is ProxyResult.Error -> call.respond(HttpStatusCode.fromValue(res.status), mapOf("error" to res.message))
            }
        }

        get("/stickers/telegram/file/{fileId}") {
            val proxy = telegramStickers ?: return@get call.respond(
                HttpStatusCode.ServiceUnavailable,
                mapOf("error" to "telegram sticker proxy not configured"),
            )
            val fileId = call.parameters["fileId"] ?: return@get call.respond(HttpStatusCode.BadRequest)
            val transcode = call.request.queryParameters["transcode"] == "1"
            val kind = call.request.queryParameters["kind"]
            val clientIp = clientIpForRateLimit(call)
            when (val res = proxy.getStickerFile(fileId, transcode, kind, clientIp)) {
                is ProxyResult.Ok -> call.respondBytes(res.value, ContentType.parse(res.contentType))
                is ProxyResult.Error -> call.respond(HttpStatusCode.fromValue(res.status), mapOf("error" to res.message))
            }
        }
    }
}

/**
 * POST `/~/login` with `password=<+code>` to mint a session cookie.
 * Returns the full Cookie header value to send back on subsequent
 * requests, or null on failure.
 */
private fun loginToShip(http: OkHttpClient, shipUrl: String, code: String): String? {
    val form = "password=${code.removePrefix("~")}"
    val req = Request.Builder()
        .url("$shipUrl/~/login")
        .post(form.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
        .build()
    return runCatching {
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            // Urbit returns Set-Cookie: urbauth-~ship=...; Path=/
            // We only need the name=value part.
            val raw = resp.headers("Set-Cookie")
                .firstOrNull { it.startsWith("urbauth-") } ?: return null
            raw.substringBefore(';').trim()
        }
    }.getOrNull()
}

/** Why the app removed a device, from the words it sends; anything else is said as unknown. */
internal fun removalReason(reason: String?): String = when (reason) {
    "ship-push" -> "the app moved it to its ship's own push (%trunk), which pushes to it now"
    "off" -> "the owner turned the relay off for this ship"
    "forgotten" -> "the ship was forgotten on that device"
    else -> "the app asked, giving no reason (an older Talon)"
}
