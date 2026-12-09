package io.nisfeb.talon.urbit

import io.nisfeb.talon.data.MessageEntity
import io.nisfeb.talon.util.decodeWebpDimensions
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StickerFormatTest {

    @Test
    fun `sticker alt round-trips with emoji, without emoji, and escapes pipes and brackets`() {
        val manifest = "https://cdn.example.com/stickers/cats/pack.json"
        val withEmoji = encodeStickerAlt(
            emoji = "🐱",
            packRef = manifest,
            packTitle = "100% Cats | %7C [Best]",
            stickerId = "s|1]",
        )
        assertTrue(withEmoji.startsWith("🐱 [sticker|1|"))
        val decoded = assertNotNull(decodeStickerAlt(withEmoji))
        assertEquals("🐱", decoded.emoji)
        assertEquals(manifest, decoded.packRef)
        assertEquals("100% Cats | %7C [Best]", decoded.packTitle)
        assertEquals("s|1]", decoded.stickerId)

        val bare = encodeStickerAlt("", manifest, "Minimal", "s2")
        assertTrue(bare.startsWith("[sticker|1|"))
        val decodedBare = assertNotNull(decodeStickerAlt(bare))
        assertEquals("", decodedBare.emoji)
        assertEquals("Minimal", decodedBare.packTitle)
        assertEquals("s2", decodedBare.stickerId)
    }

    @Test
    fun `normal image alt is never misclassified as a sticker and unsafe packRef is nulled`() {
        assertNull(decodeStickerAlt(""))
        assertNull(decodeStickerAlt("a sunset photo"))
        assertNull(decodeStickerAlt("[sticker|2|https://example.com/p.json|T|1]"))
        val insecure = assertNotNull(decodeStickerAlt("[sticker|1|http://insecure.example.com/p.json|T|1]"))
        assertNull(insecure.packRef)
        val loopback = assertNotNull(decodeStickerAlt("[sticker|1|https://127.0.0.1/p.json|T|1]"))
        assertNull(loopback.packRef)
        // Oversized prefix text before the sticker tag must not spoof chat previews.
        assertNull(decodeStickerAlt("Visit scam.example.com now [sticker|1|https://cdn.example.com/p.json|T|1]"))
    }

    @Test
    fun `SSRF guard rejects non-https, localhost, loopback, link-local, and RFC1918 addresses`() {
        assertTrue(isSafeRemoteHttpsUrl("https://cdn.example.com/stickers/pack.json"))
        assertTrue(isSafeRemoteHttpsUrl("https://s3.us-east-1.amazonaws.com/bucket/p.json?v=1"))

        val unsafe = listOf(
            "http://cdn.example.com/pack.json",
            "file:///etc/passwd",
            "javascript:alert(1)",
            "https://localhost/pack.json",
            "https://localhost./pack.json",
            "https://sub.localhost/pack.json",
            "https://127.0.0.1/pack.json",
            "https://127.1/pack.json",
            "https://2130706433/pack.json",
            "https://0x7f.0.0.1/pack.json",
            "https://0177.0.0.1/pack.json",
            "https://10.0.0.5/pack.json",
            "https://172.16.1.1/pack.json",
            "https://172.31.255.254/pack.json",
            "https://192.168.1.1/pack.json",
            "https://169.254.169.254/latest/meta-data",
            "https://0.0.0.0/pack.json",
            "https://[::1]/pack.json",
            "https://[::ffff:127.0.0.1]/pack.json",
            "https://[fe80::1]/pack.json",
            "https://[fc00::1]/pack.json",
            "https://user:pass@cdn.example.com/pack.json",
        )
        for (url in unsafe) {
            assertFalse(isSafeRemoteHttpsUrl(url), "expected unsafe: $url")
        }
    }

    @Test
    fun `Telegram sticker link and bare pack name parser handles all forms`() {
        assertEquals("AnimatedCats", parseTelegramPackName("https://t.me/addstickers/AnimatedCats"))
        assertEquals("AnimatedCats", parseTelegramPackName("http://telegram.me/addstickers/AnimatedCats?foo=1"))
        assertEquals("AnimatedCats", parseTelegramPackName("tg://addstickers?set=AnimatedCats"))
        assertEquals("AnimatedCats", parseTelegramPackName("AnimatedCats"))
        assertTrue(isTelegramStickerLink("https://t.me/addstickers/AnimatedCats"))
        assertTrue(isTelegramStickerLink("tg://addstickers?set=AnimatedCats"))
        assertFalse(isTelegramStickerLink("AnimatedCats"))
        assertNull(parseTelegramPackName("https://example.com/not-telegram"))
        assertNull(parseTelegramPackName("../bad"))
    }

    @Test
    fun `Story parses sticker image block as StoryPart Sticker with Tlon 4-field wire shape`() {
        val alt = encodeStickerAlt("🎉", "https://cdn.example.com/p.json", "Party", "s1")
        val story = buildJsonArray {
            add(buildJsonObject {
                put("block", buildJsonObject {
                    put("image", buildJsonObject {
                        put("src", "https://cdn.example.com/s1.webp")
                        put("width", 512)
                        put("height", 384)
                        put("alt", alt)
                    })
                })
            })
        }
        val parts = Story.parse(story)
        assertEquals(1, parts.size)
        val sticker = parts.single() as StoryPart.Sticker
        assertEquals("https://cdn.example.com/s1.webp", sticker.src)
        assertEquals(512, sticker.width)
        assertEquals(384, sticker.height)
        assertEquals("🎉", sticker.emoji)
        assertEquals("https://cdn.example.com/p.json", sticker.packRef)
        assertEquals("Party", sticker.packTitle)
        assertEquals("s1", sticker.stickerId)

        assertEquals("🎉 Sticker", Story.plainText(story))
        // Stickers must NOT pollute the Images/Media gallery tab.
        val msg = MessageEntity(
            whom = "~bus",
            id = "~zod/1",
            author = "~zod",
            sentMs = 1L,
            contentJson = story.toString(),
            kind = "chat",
        )
        assertTrue(MediaClassifier.extractMedia(msg).isEmpty())
    }

    @Test
    fun `TalonLink StickerPack round-trips and rejects unsafe URLs`() {
        val url = "https://cdn.example.com/stickers/p1/pack.json"
        val deep = TalonLink.forStickerPack(url)
        val parsed = TalonLink.parse(deep) as TalonLink.StickerPack
        assertEquals(url, parsed.manifestUrl)

        assertNull(TalonLink.parse("talon://sticker?manifest=http%3A%2F%2F127.0.0.1%2Fpack.json"))
    }

    @Test
    fun `StickerPackManifest parses valid pack json and rejects bad versions or unsafe URLs`() {
        val raw = """
            {
              "schema": 1,
              "id": "pack-1",
              "title": "Test Pack",
              "author": "~zod",
              "version": 2,
              "coverId": "s1",
              "stickers": [
                {
                  "id": "s1",
                  "src": "https://cdn.example.com/s1.webp",
                  "mime": "image/webp",
                  "width": 512,
                  "height": 512,
                  "animated": false,
                  "emojis": ["😀"],
                  "sha256": "abc123"
                }
              ]
            }
        """.trimIndent()
        val manifest = StickerPackManifest.parseAndValidate(raw).getOrThrow()
        assertEquals("pack-1", manifest.id)
        assertEquals("Test Pack", manifest.title)
        assertEquals(1, manifest.stickers.size)

        val unsafeSticker = raw.replace("https://cdn.example.com/s1.webp", "http://192.168.1.1/s1.webp")
        assertTrue(StickerPackManifest.parseAndValidate(unsafeSticker).isFailure)

        val badSchema = raw.replace("\"schema\": 1", "\"schema\": 99")
        assertTrue(StickerPackManifest.parseAndValidate(badSchema).isFailure)
    }

    @Test
    fun `decodeWebpDimensions reads VP8X canvas width and height`() {
        // 512 x 256 => width-1 = 511 (0xFF, 0x01, 0x00), height-1 = 255 (0xFF, 0x00, 0x00)
        val vp8x = "RIFF".encodeToByteArray() + byteArrayOf(22, 0, 0, 0) +
            "WEBP".encodeToByteArray() +
            "VP8X".encodeToByteArray() + byteArrayOf(10, 0, 0, 0) +
            byteArrayOf(0x10, 0, 0, 0, 0xFF.toByte(), 0x01, 0x00, 0xFF.toByte(), 0x00, 0x00)
        assertEquals(512 to 256, decodeWebpDimensions(vp8x))
    }

    @Test
    fun `deterministic upload name is 32 lowercase hex chars plus sanitized extension`() {
        val sha = contentSha256Hex("hello world".encodeToByteArray())
        val a = deterministicUploadName("salt-1", sha, "my sticker.webp", "image/webp")
        val b = deterministicUploadName("salt-1", sha, "different-name.webp", "image/webp")
        val c = deterministicUploadName("salt-2", sha, "my sticker.webp", "image/webp")
        assertEquals(a, b)
        assertTrue(a != c)
        assertTrue(Regex("^[0-9a-f]{32}\\.webp$").matches(a), a)
        assertEquals("salt-a", mergeUploadSalt("salt-b", "salt-a"))
        assertEquals("salt-a", mergeUploadSalt("salt-a", "salt-b"))
    }

    @Test
    fun `Option B sticker reaction round-trips and satisfies Tlon getNativeEmoji fallback rules`() {
        val encoded = encodeStickerReaction(
            emoji = "🐱 😀",
            src = "https://cdn.example.com/stickers/s1.webp",
            packRef = "https://cdn.example.com/stickers/pack.json",
            packTitle = "100% Cats | [Best]",
            stickerId = "s|1]",
        )
        // Exact invariants from tlon-apps/packages/ui/src/components/Emoji/data.ts:
        assertFalse(':' in encoded, "Tlon rejects reactions containing ':'")
        val visibleInTlon = encoded.filterNot { it.code in 0xFE00..0xFE0F }
        assertEquals("🐱", visibleInTlon)
        // First VS char right after fallback emoji must be U+FE0F (emoji color presentation).
        assertEquals('\uFE0F', encoded[visibleInTlon.length])

        val decoded = assertNotNull(decodeStickerReaction(encoded))
        assertEquals("🐱", decoded.emoji)
        assertEquals("https://cdn.example.com/stickers/s1.webp", decoded.src)
        assertEquals("https://cdn.example.com/stickers/pack.json", decoded.packRef)
        assertEquals("100% Cats | [Best]", decoded.packTitle)
        assertEquals("s|1]", decoded.stickerId)

        // Blank / ASCII / long fallback sanitizes to ✨.
        val fallbackEncoded = encodeStickerReaction(
            emoji = "not-an-emoji",
            src = "https://cdn.example.com/s2.webp",
            packRef = "https://cdn.example.com/p.json",
            packTitle = "P",
            stickerId = "s2",
        )
        assertEquals("✨", fallbackEncoded.filterNot { it.code in 0xFE00..0xFE0F })
        assertEquals("✨", assertNotNull(decodeStickerReaction(fallbackEncoded)).emoji)

        // Ordinary emojis are never misclassified as sticker reactions.
        assertNull(decodeStickerReaction("👍"))
        assertNull(decodeStickerReaction("❤️"))
        assertNull(decodeStickerReaction(":fire:"))
        assertNull(decodeStickerReaction(""))

        // SSRF guard rejects unsafe src URLs on reactions.
        val unsafeSrc = encodeStickerReaction(
            emoji = "🔥",
            src = "http://127.0.0.1/evil.webp",
            packRef = "https://cdn.example.com/p.json",
            packTitle = "Bad",
            stickerId = "s1",
        )
        assertNull(decodeStickerReaction(unsafeSrc))

        // ReactionPalette.normalize preserves sticker reactions while normalizing normal emojis.
        assertEquals(encoded, io.nisfeb.talon.ui.ReactionPalette.normalize(encoded))
        assertEquals("❤", io.nisfeb.talon.ui.ReactionPalette.normalize("❤️"))
        assertEquals("🐱 Sticker", io.nisfeb.talon.ui.ReactionPalette.label(encoded))
    }
}
