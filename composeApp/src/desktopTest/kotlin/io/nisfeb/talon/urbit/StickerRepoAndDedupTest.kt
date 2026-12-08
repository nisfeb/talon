package io.nisfeb.talon.urbit

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.STICKERS_MIGRATION
import io.nisfeb.talon.data.UploadSaltEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class StickerRepoAndDedupTest {
    private val tmpDirs = mutableListOf<File>()
    private val dbs = mutableListOf<AppDatabase>()
    private val repos = mutableListOf<TlonChatRepo>()

    private fun newDb(): AppDatabase {
        val dir = createTempDirectory("talon-sticker-test-").toFile().also { tmpDirs += it }
        return Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver())
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
            .also { dbs += it }
    }

    private fun ownBucket(ship: FakeShip, bucket: String = "pics", base: String = "https://pics.test") {
        ship.scries["storage/credentials"] =
            """{"storage-update":{"credentials":{"endpoint":"https://s3.test","access-key-id":"AK","secret-access-key":"SK"}}}"""
        ship.scries["storage/configuration"] =
            """{"storage-update":{"configuration":{"current-bucket":"$bucket","region":"","public-url-base":"$base","service":"credentials"}}}"""
    }

    @AfterTest
    fun tearDown() {
        repos.forEach { runCatching { it.stop() } }
        dbs.forEach { runCatching { closeAfter(it) } }
        tmpDirs.forEach { runCatching { it.deleteRecursively() } }
    }

    private fun sampleWebp(tag: Int = 1): ByteArray {
        val vp8x = "VP8X".encodeToByteArray() + byteArrayOf(10, 0, 0, 0) +
            byteArrayOf(0x10, 0, 0, 0, 0xFF.toByte(), 0x01, 0x00, 0xFF.toByte(), 0x01, 0x00)
        val vp8l = "VP8L".encodeToByteArray() + byteArrayOf(8, 0, 0, 0) +
            byteArrayOf(0x2F, tag.toByte(), 0x10, 0x20, 0x30, 0x40, 0x50, 0x60)
        val body = "WEBP".encodeToByteArray() + vp8x + vp8l
        val sz = body.size
        return "RIFF".encodeToByteArray() +
            byteArrayOf((sz and 0xff).toByte(), ((sz shr 8) and 0xff).toByte(), ((sz shr 16) and 0xff).toByte(), ((sz shr 24) and 0xff).toByte()) +
            body
    }

    @Test
    fun `migration 59 to 60 creates all five sticker and upload dedup tables cleanly`() {
        val dir = createTempDirectory("talon-mig60-").toFile().also { tmpDirs += it }
        val driver = BundledSQLiteDriver()
        val conn = driver.open(File(dir, "mig.db").absolutePath)
        try {
            STICKERS_MIGRATION.migrate(conn)
            val tables = mutableSetOf<String>()
            conn.prepare("SELECT name FROM sqlite_master WHERE type='table'").use { stmt ->
                while (stmt.step()) tables += stmt.getText(0)
            }
            for (expected in listOf("upload_cache", "upload_salt", "sticker_packs", "stickers", "sticker_usage")) {
                assertTrue(expected in tables, "missing table $expected in $tables")
            }
            // Idempotent re-run must not throw.
            STICKERS_MIGRATION.migrate(conn)
            // Verify inserts work against the migrated schema.
            conn.execSQL("INSERT INTO upload_salt (id, salt) VALUES (0, 'deadbeef')")
        } finally {
            conn.close()
        }
    }

    @Test
    fun `uploadImage deduplicates across calls, invalidates on bucket switch, and HEAD-dedups across devices`() = runBlocking {
        val ship = FakeShip("~zod")
        val events = ship.channel.events().launchIn(this)
        try {
            ownBucket(ship, bucket = "pics", base = "https://pics.test")
            val stored = ConcurrentHashMap<String, ByteArray>()
            val putCount = AtomicInteger(0)
            val headCount = AtomicInteger(0)
            ship.answerApi = { method, path, body ->
                when {
                    method == "HEAD" && stored.containsKey(path) -> {
                        headCount.incrementAndGet()
                        ""
                    }
                    method == "HEAD" -> {
                        headCount.incrementAndGet()
                        null
                    }
                    method == "PUT" && path.startsWith("/pics/") -> {
                        putCount.incrementAndGet()
                        stored[path] = body.encodeToByteArray()
                        ""
                    }
                    method == "PUT" && path.startsWith("/pics2/") -> {
                        putCount.incrementAndGet()
                        stored[path] = body.encodeToByteArray()
                        ""
                    }
                    else -> null
                }
            }

            // Device A uploads the same image twice -> only 1 PUT (second hits Room upload_cache).
            val dbA = newDb()
            val repoA = TlonChatRepo(dbA).also {
                repos += it
                it.attachForTest(ship.channel, "~zod", http = ship.http, base = "https://my.ship")
            }
            val img = byteArrayOf(10, 20, 30, 40, 50)
            val url1 = repoA.uploadImage(img, "image/png", "cat.png")
            val url2 = repoA.uploadImage(img, "image/png", "same-cat-renamed.png")
            assertEquals(url1, url2)
            assertEquals(1, putCount.get(), "same content must only PUT once on Device A")

            // Device B has a fresh DB but the synced ship upload salt -> HEAD returns 200 -> 0 extra PUTs!
            val salt = assertNotNull(dbA.uploadCache().getSalt())
            val dbB = newDb()
            dbB.uploadCache().upsertSalt(UploadSaltEntity(salt = salt))
            val repoB = TlonChatRepo(dbB).also {
                repos += it
                it.attachForTest(ship.channel, "~zod", http = ship.http, base = "https://my.ship")
            }
            val urlB = repoB.uploadImage(img, "image/png", "cat-from-phone.png")
            assertEquals(url1, urlB)
            assertEquals(1, putCount.get(), "Device B with same salt should reuse S3 object via HEAD")
            assertTrue(headCount.get() >= 1)

            // Switching S3 bucket changes storageFingerprint -> uploads to the new bucket.
            ownBucket(ship, bucket = "pics2", base = "https://pics2.test")
            val urlNewBucket = repoA.uploadImage(img, "image/png", "cat.png")
            assertTrue(urlNewBucket.startsWith("https://pics2.test/"), urlNewBucket)
            assertEquals(2, putCount.get())
        } finally {
            events.cancel()
        }
    }

    @Test
    fun `HEAD returning 403 falls back cleanly to PUT`() = runBlocking {
        val ship = FakeShip("~zod")
        val events = ship.channel.events().launchIn(this)
        try {
            ownBucket(ship)
            var puts = 0
            ship.answerApi = { method, path, _ ->
                if (method == "PUT" && path.startsWith("/pics/")) {
                    puts++
                    ""
                } else null
            }
            val db = newDb()
            val repo = TlonChatRepo(db).also {
                repos += it
                it.attachForTest(ship.channel, "~zod", http = ship.http, base = "https://my.ship")
            }
            val url = repo.uploadImage(byteArrayOf(7, 8, 9), "image/png", "a.png")
            assertTrue(url.startsWith("https://pics.test/"))
            assertEquals(1, puts)
        } finally {
            events.cancel()
        }
    }

    @Test
    fun `sending a sticker produces strict 4-field Tlon block image wire shape`() = runBlocking {
        val ship = FakeShip("~zod")
        val events = ship.channel.events().launchIn(this)
        try {
            val db = newDb()
            val repo = TlonChatRepo(db).also {
                repos += it
                it.attachForTest(ship.channel, "~zod", http = ship.http, base = "https://my.ship")
            }
            val alt = encodeStickerAlt("🐱", "https://cdn.example.com/p/pack.json", "Cats", "s1")
            repo.sendImage(
                whom = "~bus",
                src = "https://cdn.example.com/p/s1.webp",
                width = 512,
                height = 512,
                alt = alt,
            )
            val poke = ship.pokes.first { it.app == "chat" }
            val content = poke.json.jsonObject["diff"]!!.jsonObject["delta"]!!.jsonObject["add"]!!.jsonObject["essay"]!!
                .jsonObject["content"]!!.jsonArray
            val imageObj = content.single().jsonObject["block"]!!.jsonObject["image"]!!.jsonObject
            assertEquals(setOf("src", "width", "height", "alt"), imageObj.keys)
            assertEquals("https://cdn.example.com/p/s1.webp", imageObj["src"]!!.jsonPrimitive.content)
            assertEquals(alt, imageObj["alt"]!!.jsonPrimitive.content)
        } finally {
            events.cancel()
        }
    }

    @Test
    fun `custom pack publish runs on repo scope, syncs via SettingsSync, and hydrates on second device`() = runBlocking {
        val dbA = newDb()
        val dbB = newDb()
        val uploads = ConcurrentHashMap<String, ByteArray>()
        val uploadCounts = AtomicInteger(0)
        val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        val syncA = SettingsSyncImpl(db = dbA, aiSettings = FakeAiSettings())
        val syncB = SettingsSyncImpl(db = dbB, aiSettings = FakeAiSettings())

        val remoteHttp = HttpClient(MockEngine { req ->
            val path = req.url.encodedPath
            val bytes = uploads[path]
            if (bytes != null) {
                respond(bytes, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
            } else {
                respond("not found", HttpStatusCode.NotFound)
            }
        })

        val fakeUpload: suspend (ByteArray, String, String, String, Boolean, Boolean) -> String =
            { bytes, _, fileName, prefix, _, _ ->
                uploadCounts.incrementAndGet()
                val key = "/$prefix/$fileName"
                uploads[key] = bytes
                "https://cdn.example.com$key"
            }

        val stickerRepoA = StickerRepo(
            db = dbA,
            http = remoteHttp,
            upload = fakeUpload,
            ourPatp = { "~zod" },
            settingsSync = syncA,
            scope = repoScope,
        )
        val stickerRepoB = StickerRepo(
            db = dbB,
            http = remoteHttp,
            upload = fakeUpload,
            ourPatp = { "~zod" },
            settingsSync = syncB,
            scope = repoScope,
        )

        val drafts = listOf(
            CustomStickerDraft(id = "s1", fileName = "one.webp", mimeType = "image/webp", rawBytes = sampleWebp(1), emojis = listOf("😀")),
            CustomStickerDraft(id = "s2", fileName = "two.webp", mimeType = "image/webp", rawBytes = sampleWebp(2), emojis = listOf("🔥")),
        )
        val pack = stickerRepoA.publishCustomPack(title = "My Pack", items = drafts).getOrThrow()
        assertEquals("My Pack", pack.title)
        assertEquals(2, dbA.stickers().stickersForPack(pack.packId).size)

        // Simulate SettingsSync delivering BUCKET_STICKER_PACKS to Device B.
        val bucket = buildJsonObject {
            put(pack.packId, buildJsonObject {
                put("manifestUrl", pack.manifestUrl)
                put("title", pack.title)
                put("version", pack.version)
                put("sortOrder", pack.sortOrder)
                pack.author?.let { put("author", it) }
                pack.source?.let { put("source", it) }
                pack.coverUrl?.let { put("coverUrl", it) }
            })
        }
        syncB.applyBucket(SettingsSyncImpl.BUCKET_STICKER_PACKS, bucket)
        assertEquals(1, dbB.stickers().allPacks().size)
        assertEquals(0, dbB.stickers().countForPack(pack.packId))

        // Device B hydrates all stickers directly from the hosted pack.json manifest.
        val hydrated = stickerRepoB.syncMissingManifests()
        assertEquals(1, hydrated)
        val stickersB = dbB.stickers().stickersForPack(pack.packId)
        assertEquals(2, stickersB.size)
        assertEquals("😀", stickersB[0].emojis)

        // Uninstalling the pack on A removes it and applying the emptied tombstone wipes B.
        stickerRepoA.uninstallPack(pack.packId)
        assertEquals(0, dbA.stickers().allPacks().size)
        syncB.applyBucket(
            SettingsSyncImpl.BUCKET_STICKER_PACKS,
            buildJsonObject { put(SettingsSyncImpl.ENTRY_EMPTIED, true) },
        )
        assertEquals(0, dbB.stickers().allPacks().size)
        repoScope.cancel()
    }

    @Test
    fun `extractArchiveDrafts reads zip and wastickers with title and stickers`() {
        val db = newDb()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val http = HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) })
        val repo = StickerRepo(db, http, { _, _, _, _, _, _ -> "" }, { "~zod" }, null, scope = scope)

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("title.txt"))
            zos.write("Cool Archive Pack".encodeToByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("01_wave.webp"))
            zos.write(sampleWebp(1))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("02_party.webp"))
            zos.write(sampleWebp(2))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("README.txt"))
            zos.write("ignored".encodeToByteArray())
            zos.closeEntry()
        }

        val (title, drafts) = repo.extractArchiveDrafts(baos.toByteArray()).getOrThrow()
        assertEquals("Cool Archive Pack", title)
        assertEquals(2, drafts.size)
        assertEquals("image/webp", drafts[0].mimeType)
        scope.cancel()
    }

    @Test
    fun `Telegram eager import via relay falls back to thumbnail on 422 and hosts pack on user storage`() = runBlocking {
        val db = newDb()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val uploaded = ConcurrentHashMap<String, ByteArray>()

        val http = HttpClient(MockEngine { req ->
            val path = req.url.encodedPath
            val transcode = req.url.parameters["transcode"] == "1"
            when {
                path == "/stickers/telegram/CatsPack" -> respond(
                    """
                    {
                      "name": "CatsPack",
                      "title": "Cats Pack",
                      "stickers": [
                        {"fileId":"f1","fileUniqueId":"u1","emoji":"🐱","width":512,"height":512,"kind":"static"},
                        {"fileId":"f2","fileUniqueId":"u2","thumbFileId":"f2_thumb","emoji":"🎉","width":512,"height":512,"kind":"video"}
                      ]
                    }
                    """.trimIndent(),
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                )
                path == "/stickers/telegram/file/f1" -> respond(
                    sampleWebp(1),
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "image/webp"),
                )
                path == "/stickers/telegram/file/f2" && transcode -> respond(
                    "transcoding unavailable",
                    HttpStatusCode.UnprocessableEntity,
                )
                path == "/stickers/telegram/file/f2_thumb" -> respond(
                    sampleWebp(2),
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "image/webp"),
                )
                else -> respond("not found", HttpStatusCode.NotFound)
            }
        })

        val repo = StickerRepo(
            db = db,
            http = http,
            upload = { bytes, _, fileName, prefix, _, _ ->
                val key = "/$prefix/$fileName"
                uploaded[key] = bytes
                "https://cdn.example.com$key"
            },
            ourPatp = { "~zod" },
            settingsSync = null,
            relayEndpoint = { "https://relay.example.com" },
            telegramBotToken = { "" },
            scope = scope,
        )

        val preview = repo.previewTelegramPack("https://t.me/addstickers/CatsPack").getOrThrow()
        assertEquals("Cats Pack", preview.title)
        assertEquals(2, preview.stickers.size)

        val pack = repo.importTelegramPack(preview).getOrThrow()
        assertEquals("Cats Pack", pack.title)
        assertEquals("telegram:CatsPack", pack.source)
        assertTrue(pack.manifestUrl.startsWith("https://cdn.example.com/"), "pack must be hosted on user storage: ${pack.manifestUrl}")
        val doneState = assertIs<StickerJobState.Done>(repo.jobState.value)
        val note = assertNotNull(doneState.note, "should report still-image fallback note")
        assertTrue("still" in note.lowercase(), note)

        val installedStickers = db.stickers().stickersForPack(pack.packId)
        assertEquals(2, installedStickers.size)
        assertTrue(installedStickers.all { it.hostedUrl.startsWith("https://cdn.example.com/") })
        scope.cancel()
    }

    @Test
    fun `Telegram preview returns clear failure when relay returns 503`() = runBlocking {
        val db = newDb()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val http = HttpClient(MockEngine {
            respond("""{"error":"Telegram sticker import is not enabled on this relay"}""", HttpStatusCode.ServiceUnavailable)
        })
        val repo = StickerRepo(
            db = db,
            http = http,
            upload = { _, _, _, _, _, _ -> "" },
            ourPatp = { "~zod" },
            settingsSync = null,
            relayEndpoint = { "https://relay.example.com" },
            telegramBotToken = { "" },
            scope = scope,
        )
        val res = repo.previewTelegramPack("CatsPack")
        assertTrue(res.isFailure)
        assertTrue("enabled" in (res.exceptionOrNull()?.message ?: "").lowercase())
        scope.cancel()
    }
}
