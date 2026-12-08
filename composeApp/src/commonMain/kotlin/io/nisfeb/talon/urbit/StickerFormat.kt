package io.nisfeb.talon.urbit

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Wire encoding and manifest schema for Talon stickers.
 *
 * Stickers ride inside a standard 4-field Tlon `block.image` (`src`, `width`,
 * `height`, `alt`) so Tlon web/mobile render them as inline images with zero
 * backend changes. Talon recognizes the structured marker inside `alt`:
 *
 *   [<emoji> ][sticker|1|<packRef>|<packTitle>|<stickerId>]
 *
 * Every installed pack — custom, `.zip`, Telegram, or peer-installed — is
 * hosted as an immutable `pack.json` manifest at an `https://` URL.
 */
data class StickerTag(
    val emoji: String,
    /** Validated `https://` URL to the pack's `pack.json` manifest, or null if invalid/untrusted. */
    val packRef: String?,
    val packTitle: String,
    val stickerId: String,
)

private const val STICKER_TAG_VERSION = "1"
private val STICKER_ALT_RE = Regex("""^([^\[\n]*?)\s*\[sticker\|1\|([^|\]]+)\|([^|\]]+)\|([^\]]+)]$""")
private val TELEGRAM_SET_NAME_RE = Regex("""^[A-Za-z][A-Za-z0-9_]{0,63}$""")
private val TELEGRAM_URL_RE = Regex(
    """^(?:https?://)?(?:t\.me|telegram\.me|telegram\.dog)/addstickers/([A-Za-z][A-Za-z0-9_]{0,63})(?:[/?#].*)?$""",
    RegexOption.IGNORE_CASE,
)
private val TELEGRAM_SCHEME_RE = Regex(
    """^tg://addstickers\?(?:[^#]*&)?set=([A-Za-z][A-Za-z0-9_]{0,63})(?:&.*)?$""",
    RegexOption.IGNORE_CASE,
)

private fun escTag(s: String): String =
    s.replace("%", "%25").replace("|", "%7C").replace("]", "%5D").replace("\n", " ").trim()

private fun unescTag(s: String): String =
    s.replace("%5D", "]").replace("%7C", "|").replace("%25", "%")

/** Build the `block.image.alt` cord for a sticker message. */
fun encodeStickerAlt(
    emoji: String,
    packRef: String,
    packTitle: String,
    stickerId: String,
): String {
    val tag = "[sticker|$STICKER_TAG_VERSION|${escTag(packRef)}|${escTag(packTitle)}|${escTag(stickerId)}]"
    val lead = emoji.trim().take(16)
    return if (lead.isEmpty()) tag else "$lead $tag"
}

/** Parse a `block.image.alt` cord as a Talon sticker tag, or null for an ordinary image. */
fun decodeStickerAlt(alt: String?): StickerTag? {
    if (alt.isNullOrBlank() || "[sticker|1|" !in alt) return null
    val m = STICKER_ALT_RE.matchEntire(alt.trim()) ?: return null
    val emoji = m.groupValues[1].trim()
    if (emoji.length > 16) return null
    val rawRef = unescTag(m.groupValues[2]).trim()
    val packTitle = unescTag(m.groupValues[3]).trim()
    val stickerId = unescTag(m.groupValues[4]).trim()
    if (packTitle.isEmpty() || stickerId.isEmpty()) return null
    val safeRef = rawRef.takeIf(::isSafeRemoteHttpsUrl)
    return StickerTag(
        emoji = emoji,
        packRef = safeRef,
        packTitle = packTitle,
        stickerId = stickerId,
    )
}

/** Human-readable preview text for conversation lists, citations, search, and notifications. */
fun stickerPlainText(emoji: String?): String {
    val e = emoji?.trim().orEmpty()
    return if (e.isEmpty()) "Sticker" else "$e Sticker"
}

/**
 * Syntactic URL guard for remote sticker manifests and media: allows only
 * public `https://` URLs and rejects credentials, localhost/local TLDs,
 * IPv4/IPv6 loopback/link-local/RFC-1918/CGNAT literals, shorthand/decimal
 * IPv4 forms (`127.1`, `2130706433`), and IPv4-mapped IPv6 (`::ffff:...`).
 * Note: does not perform DNS resolution; callers should also disable
 * cross-host redirects and cap response body sizes.
 */
fun isSafeRemoteHttpsUrl(url: String): Boolean {
    val trimmed = url.trim()
    if (!trimmed.startsWith("https://", ignoreCase = true)) return false
    if (trimmed.any { it.isWhitespace() || it.code < 0x20 }) return false
    val authority = trimmed.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
    if (authority.isEmpty() || '@' in authority) return false
    val rawHost = if (authority.startsWith('[')) {
        authority.substringAfter('[').substringBefore(']')
    } else {
        authority.substringBefore(':')
    }.lowercase()
    val host = rawHost.trimEnd('.')
    if (host.isEmpty() || ('.' !in host && ':' !in host)) return false
    if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) return false
    if (':' in host) {
        // IPv6 literal: block loopback, unspecified, link-local, unique-local, and IPv4-mapped forms.
        if (host == "::1" || host == "::" || host.startsWith("fe80:") ||
            host.startsWith("fc") || host.startsWith("fd") ||
            host.startsWith("::ffff:") || host.startsWith("0:0:0:0:0:ffff:")
        ) return false
        return true
    }
    // Reject shorthand/numeric/octal/hex IPv4 literals (e.g. 127.1, 0x7f000001, 2130706433)
    // as well as standard dotted-quad private/loopback ranges.
    if (isSuspiciousOrPrivateIpv4(host)) return false
    return true
}

/** Extracts normalized lowercase host from an `https://` URL, or null if malformed. */
internal fun urlHost(url: String): String? {
    val trimmed = url.trim()
    if (!trimmed.startsWith("https://", ignoreCase = true)) return null
    val authority = trimmed.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
    if (authority.isEmpty() || '@' in authority) return null
    val raw = if (authority.startsWith('[')) {
        authority.substringAfter('[').substringBefore(']')
    } else {
        authority.substringBefore(':')
    }.lowercase().trimEnd('.')
    return raw.takeIf { it.isNotEmpty() }
}

private fun isSuspiciousOrPrivateIpv4(host: String): Boolean {
    val parts = host.split('.')
    val allNumeric = parts.all { p ->
        p.isNotEmpty() && (
            p.all { it in '0'..'9' } ||
                (p.startsWith("0x") && p.length > 2 && p.drop(2).all { it in '0'..'9' || it in 'a'..'f' })
            )
    }
    if (!allNumeric) return false
    // Any non-4-part numeric host (e.g. 127.1, 0x7f.1) or leading-zero octal is rejected outright.
    if (parts.size != 4) return true
    if (parts.any { it.startsWith("0x") || (it.length > 1 && it.startsWith("0")) }) return true
    val octets = parts.map { it.toIntOrNull() ?: return true }
    if (octets.any { it !in 0..255 }) return true
    val a = octets[0]
    val b = octets[1]
    return a == 0 ||
        a == 10 ||
        a == 127 ||
        (a == 169 && b == 254) ||
        (a == 172 && b in 16..31) ||
        (a == 192 && b == 168) ||
        (a == 100 && b in 64..127)
}

/**
 * Extract a validated Telegram sticker pack short name from a `t.me/addstickers/<name>`,
 * `tg://addstickers?set=<name>`, `tg:<name>`, or bare `<name>` string.
 */
fun parseTelegramPackName(input: String, allowBareName: Boolean = true): String? {
    val t = input.trim()
    if (t.isEmpty()) return null
    TELEGRAM_URL_RE.matchEntire(t)?.let { return it.groupValues[1] }
    TELEGRAM_SCHEME_RE.matchEntire(t)?.let { return it.groupValues[1] }
    if (t.startsWith("tg:", ignoreCase = true)) {
        return t.substring(3).trim().takeIf { TELEGRAM_SET_NAME_RE.matches(it) }
    }
    return if (allowBareName && TELEGRAM_SET_NAME_RE.matches(t)) t else null
}

/** True when [url] is a `t.me/addstickers/...` or `tg://addstickers?set=...` link. */
fun isTelegramStickerLink(url: String): Boolean = parseTelegramPackName(url, allowBareName = false) != null

// ───────── Pack Manifest Schema (v1) ─────────

const val STICKER_MANIFEST_SCHEMA = 1
const val MAX_STICKERS_PER_PACK = 120
const val MAX_MANIFEST_BYTES = 256 * 1024
const val MAX_STICKER_DIM = 512
const val MAX_STATIC_STICKER_BYTES = 512 * 1024
const val MAX_ANIMATED_STICKER_BYTES = 1024 * 1024

@Serializable
data class StickerManifestItem(
    val id: String,
    val src: String,
    val width: Int = 512,
    val height: Int = 512,
    val mime: String = "image/webp",
    val animated: Boolean = false,
    val emojis: List<String> = emptyList(),
    val sha256: String? = null,
)

@Serializable
data class StickerPackManifest(
    val schema: Int = STICKER_MANIFEST_SCHEMA,
    val id: String,
    val version: Int = 1,
    val title: String,
    val author: String? = null,
    val source: String? = null,
    val coverId: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val stickers: List<StickerManifestItem> = emptyList(),
) {
    fun coverSrc(): String? =
        stickers.firstOrNull { it.id == coverId }?.src ?: stickers.firstOrNull()?.src

    fun toJson(): String = STICKER_MANIFEST_JSON.encodeToString(this)

    companion object {
        private val STICKER_MANIFEST_JSON = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }

        /** Parse and strictly validate a remote or local `pack.json` manifest. */
        fun parseAndValidate(rawJson: String): Result<StickerPackManifest> = runCatching {
            require(rawJson.encodeToByteArray().size <= MAX_MANIFEST_BYTES) {
                "Sticker pack manifest exceeds ${MAX_MANIFEST_BYTES / 1024} KB limit."
            }
            val parsed = STICKER_MANIFEST_JSON.decodeFromString<StickerPackManifest>(rawJson)
            require(parsed.schema == STICKER_MANIFEST_SCHEMA) {
                "Unsupported sticker pack schema version: ${parsed.schema}."
            }
            val id = parsed.id.trim()
            val title = parsed.title.trim()
            require(id.isNotEmpty() && id.length <= 128) { "Sticker pack is missing a valid id." }
            require(title.isNotEmpty() && title.length <= 80) { "Sticker pack is missing a valid title." }
            require(parsed.version >= 1) { "Sticker pack version must be >= 1." }
            require(parsed.stickers.isNotEmpty()) { "Sticker pack has no stickers." }
            require(parsed.stickers.size <= MAX_STICKERS_PER_PACK) {
                "Sticker pack has too many stickers (max $MAX_STICKERS_PER_PACK)."
            }
            val seenIds = HashSet<String>()
            val cleaned = parsed.stickers.map { item ->
                val sid = item.id.trim()
                require(sid.isNotEmpty() && sid.length <= 128 && seenIds.add(sid)) {
                    "Sticker pack contains an invalid or duplicate sticker id."
                }
                require(isSafeRemoteHttpsUrl(item.src)) {
                    "Sticker '${sid}' has an invalid image URL."
                }
                item.copy(
                    id = sid,
                    src = item.src.trim(),
                    width = item.width.coerceIn(1, 2048),
                    height = item.height.coerceIn(1, 2048),
                    emojis = item.emojis.map { it.trim() }.filter { it.isNotEmpty() }.take(8),
                )
            }
            parsed.copy(id = id, title = title, stickers = cleaned)
        }
    }
}
