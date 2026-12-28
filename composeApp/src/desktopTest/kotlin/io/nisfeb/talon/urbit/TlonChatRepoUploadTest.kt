package io.nisfeb.talon.urbit

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.nisfeb.talon.data.AppDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Uploading a picture: through Tlon's hosting for a ship Tlon hosts that
 * has no bucket of its own, else straight to the ship's own S3 bucket,
 * and a failure that says what each way said.
 */
class TlonChatRepoUploadTest {
    private val db: AppDatabase = createTempDirectory(prefix = "talon-upload-").toFile().let { dir ->
        Room.databaseBuilder<AppDatabase>(File(dir, "t.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).fallbackToDestructiveMigration(dropAllTables = true).build()
    }
    private val ship = FakeShip("~zod")
    private val repo = TlonChatRepo(db).apply { attachForTest(ship.channel, "~zod", http = ship.http, base = "https://my.ship") }
    /** The same ship at a Tlon-hosted address. */
    private val hostedRepo = TlonChatRepo(db).apply { attachForTest(ship.channel, "~zod", http = ship.http, base = "https://zod.tlon.network") }
    private val png = byteArrayOf(1, 2, 3, 4)

    @AfterTest
    fun close() = closeAfter(db, repo, hostedRepo)

    private fun live(body: suspend CoroutineScope.() -> Unit) = runBlocking<Unit> {
        val events = ship.channel.events().launchIn(this)
        try { body() } finally { events.cancel() }
    }

    private fun hosted() {
        ship.scries["genuine/secret"] = "\"tok-1\""
        ship.answerApi = { method, path, _ ->
            when {
                method == "PUT" && path == "/v1/zod/upload" ->
                    """{"uploadUrl":"https://bucket.test/put-here?sig=1","hostedUrl":"https://cdn.test/zod/cat.png"}"""
                method == "PUT" && path == "/put-here" -> ""
                else -> null
            }
        }
    }

    private fun ownBucket(presigned: Boolean = false) {
        ship.scries["storage/credentials"] = if (presigned) """{"storage-update":{"credentials":{"endpoint":"","access-key-id":"","secret-access-key":""}}}"""
            else """{"storage-update":{"credentials":{"endpoint":"https://s3.test","access-key-id":"AK","secret-access-key":"SK"}}}"""
        ship.scries["storage/configuration"] =
            """{"storage-update":{"configuration":{"current-bucket":"pics","region":"","public-url-base":"https://pics.test","service":"${if (presigned) "presigned-url" else "credentials"}"}}}"""
    }

    @Test
    fun `a ship Tlon hosts, with no bucket of its own, uploads through Tlon's hosting`() = live {
        hosted()
        assertEquals("https://cdn.test/zod/cat.png", hostedRepo.uploadImage(png, "image/png", "photos/cat.png"))
        val asked = ship.api.first { it.startsWith("PUT /v1/zod/upload") }
        for (part in listOf("\"token\":\"tok-1\"", "\"contentLength\":4", "\"contentType\":\"image/png\"")) {
            assertTrue(part in asked, "$part in $asked")
        }
        // Tlon's hosting is told a name of chance, not the file's (2026-10-11).
        assertTrue(Regex("\"fileName\":\"[0-9a-f]{32}\\.png\"").containsMatchIn(asked) && "cat" !in asked, asked)
        assertTrue(ship.api.any { it.startsWith("PUT /put-here") }, "the bytes go to the URL it gave")
    }

    // A user's Jars ship, 2026-11-03: Talon asked Tlon's hosting first on
    // every ship with a token, sent it the ship's secret, and led the
    // failure with its refusal. Tlon's app never asks for a ship it
    // doesn't host.
    @Test
    fun `a ship Tlon doesn't host never asks Tlon's hosting, token or not`() = live {
        hosted()
        ownBucket()
        val answer = ship.answerApi
        ship.answerApi = { method, path, body -> if (method == "PUT" && path.startsWith("/pics/talon/")) "" else answer(method, path, body) }
        repo.uploadImage(png, "image/png", "cat.png")
        assertTrue(ship.api.none { "/v1/zod/upload" in it }, "nothing to Tlon's hosting: ${ship.api}")
        assertTrue(ship.api.any { it.startsWith("PUT /pics/talon/") }, "the bucket took it")
    }

    @Test
    fun `a ship Tlon hosts that has its own bucket uses the bucket`() = live {
        hosted()
        ownBucket()
        val answer = ship.answerApi
        ship.answerApi = { method, path, body -> if (method == "PUT" && path.startsWith("/pics/talon/")) "" else answer(method, path, body) }
        hostedRepo.uploadImage(png, "image/png", "cat.png")
        assertTrue(ship.api.none { "/v1/zod/upload" in it }, "its own bucket, as Tlon's app does: ${ship.api}")
    }

    @Test
    fun `a ship Tlon hosts in presigned mode uses Tlon's hosting`() = live {
        hosted()
        ownBucket(presigned = true)
        assertEquals("https://cdn.test/zod/cat.png", hostedRepo.uploadImage(png, "image/png", "cat.png"))
    }

    @Test
    fun `without hosting, the picture goes to the ship's own bucket`() = live {
        ownBucket()
        ship.answerApi = { method, path, _ -> if (method == "PUT" && path.startsWith("/pics/talon/")) "" else null }
        val url = repo.uploadImage(png, "image/png", "cat photo.png")
        assertTrue(Regex("https://pics\\.test/talon/[0-9a-f]{32}\\.png").matches(url), url)
    }

    // The bucket is public at the URL: neither the file's name nor where
    // the photo was taken goes there (2026-10-11).
    @Test
    fun `a photo reaches the bucket without its name or its location`() = live {
        ownBucket()
        ship.answerApi = { method, path, _ -> if (method == "PUT" && path.startsWith("/pics/talon/")) "" else null }
        val exif = "Exif\u0000\u0000II*\u0000\u0008\u0000\u0000\u0000\u0000\u0000GPS 40.7N 74.0W".encodeToByteArray()
        fun b(vararg x: Int) = ByteArray(x.size) { x[it].toByte() }
        val photo = b(0xFF, 0xD8, 0xFF, 0xE1, 0, exif.size + 2) + exif + b(0xFF, 0xDA, 0, 4, 1, 2, 0x5C, 0x5D, 0xFF, 0xD9)
        val url = repo.uploadImage(photo, "image/jpeg", "IMG_20261011_143012.jpg")
        assertTrue("IMG" !in url && "2026" !in url, url)
        val put = ship.api.single { it.startsWith("PUT /pics/talon/") }
        assertTrue("GPS" !in put, put)
        // The scan's two bytes, 0x5C 0x5D, are the picture itself.
        assertTrue("\\]" in put, "the picture itself went: $put")
    }

    // Re-encoded as a JPEG, a GIF went as its first frame (2026-11-01).
    @Test
    fun `a GIF reaches the bucket as a GIF, every frame, without its comment`() = live {
        ownBucket()
        ship.answerApi = { method, path, _ -> if (method == "PUT" && path.startsWith("/pics/talon/")) "" else null }
        val gif = javaClass.getResourceAsStream("/gif/two-frames.gif")!!.readBytes()
        val url = repo.uploadImage(io.nisfeb.talon.util.gifWithComment(gif, "GPS 40.7N 74.0W"), "image/gif", "cat.gif")
        assertTrue(url.endsWith(".gif"), url)
        val sent = ship.apiBytes.single { it.first.startsWith("PUT /pics/talon/") }.second
        kotlin.test.assertContentEquals(gif, sent)
        assertEquals(2, org.jetbrains.skia.Codec.makeFromData(org.jetbrains.skia.Data.makeFromBytes(sent)).frameCount)
    }

    @Test
    fun `when neither way works, the failure says what each said`() = live {
        ownBucket(presigned = true)
        val e = assertFailsWith<UploadFailed> { hostedRepo.uploadImage(png, "image/png", "cat.png") }
        // Said plainly; what each route said is behind Copy error details.
        assertTrue(e.message!!.startsWith("The upload didn't go through:") && "memex=" !in e.message!!, e.message)
        val details = io.nisfeb.talon.util.errorDetailsOf(e)
        assertTrue("memex=" in details && "presigned-url mode" in details, details)
    }

    @Test
    fun `a ship's own storage failing is said alone, without Tlon's hosting`() = live {
        hosted()
        ownBucket()
        val answer = ship.answerApi
        ship.answerApi = { method, path, body -> if (method == "PUT" && path.startsWith("/pics/talon/")) null else answer(method, path, body) }
        val e = assertFailsWith<UploadFailed> { repo.uploadImage(png, "image/png", "cat.png") }
        assertTrue("Tlon" !in e.message!!, e.message)
        assertTrue("memex" !in io.nisfeb.talon.util.errorDetailsOf(e), io.nisfeb.talon.util.errorDetailsOf(e))
    }

    // The upload goes through the signed-in client, which sent the owner's
    // login cookie to the bucket and to Tlon's hosting (2026-12-28).
    @Test
    fun `neither the bucket nor Tlon's hosting is sent the ship's login cookie`() = live {
        hosted()
        ownBucket()
        val answer = ship.answerApi
        ship.answerApi = { method, path, body -> if (method == "PUT" && path.startsWith("/pics/talon/")) "" else answer(method, path, body) }
        val cookies = java.util.concurrent.ConcurrentHashMap<String, String>()
        ship.externalHttp = { req ->
            cookies[req.url.host] = req.headers[io.ktor.http.HttpHeaders.Cookie].orEmpty()
            null
        }
        val signedIn = UrbitSession(ship.http, ship.session).apply { tryRestore("~zod") }
        repo.attachForTest(ship.channel, "~zod", http = signedIn.http, base = "https://my.ship")
        repo.uploadImage(png, "image/png", "cat.png")
        ownBucket(presigned = true)
        hostedRepo.attachForTest(ship.channel, "~zod", http = signedIn.http, base = "https://zod.tlon.network")
        hostedRepo.uploadImage(byteArrayOf(5, 6), "image/png", "dog.png")
        for (host in listOf("s3.test", "memex.tlon.network", "bucket.test")) assertEquals("", cookies[host], "$host in $cookies")
    }

    @Test
    fun `an empty file is refused before anything is sent`() = live {
        hosted()
        assertFailsWith<IllegalArgumentException> { repo.uploadImage(ByteArray(0), "image/png", "cat.png") }
        assertTrue(ship.api.isEmpty())
    }

    // A user report: proxy HTTP 502 on scry storage/credentials used to be
    // wrapped in UploadFailed blaming S3 ("your Groundwire node's storage
    // couldn't take it") and hiding isShipSlow from the composer.
    @Test
    fun `a proxy 502 on storage scry surfaces as ship slow, not a storage failure`() = live {
        ship.scryStatus = { io.ktor.http.HttpStatusCode.BadGateway }
        val e = assertFailsWith<IllegalStateException> { repo.uploadImage(png, "image/png", "cat.png") }
        assertEquals("scry storage/credentials: HTTP 502", e.message)
        assertTrue(io.nisfeb.talon.util.isShipSlow(e))
        val composer = io.nisfeb.talon.ui.ComposerState("")
        composer.failed("image", e)
        assertTrue(composer.sendErrorCalm, "shown calmly as ship slow")
        assertTrue("storage" !in composer.sendError.orEmpty(), composer.sendError)
    }

    @Test
    fun `a proxy 502 on a Tlon-hosted ship scry surfaces as ship slow without trying memex`() = live {
        ship.scryStatus = { io.ktor.http.HttpStatusCode.BadGateway }
        val e = assertFailsWith<IllegalStateException> { hostedRepo.uploadImage(png, "image/png", "cat.png") }
        assertTrue(io.nisfeb.talon.util.isShipSlow(e), e.message)
        assertTrue(ship.api.none { "/v1/zod/upload" in it }, "memex never called: ${ship.api}")
    }

    @Test
    fun `a transport drop on storage scry surfaces as ship slow, while one on S3 PUT blames storage`() = live {
        ship.loseScry = { java.io.IOException("connection reset") }
        val scryDrop = assertFailsWith<java.io.IOException> { repo.uploadImage(png, "image/png", "cat.png") }
        assertTrue(io.nisfeb.talon.util.isShipSlow(scryDrop))

        ship.loseScry = { null }
        ownBucket()
        ship.answerApi = { _, path, _ -> if (path.startsWith("/pics/talon/")) throw java.io.IOException("s3 reset") else null }
        val s3Drop = assertFailsWith<UploadFailed> { repo.uploadImage(png, "image/png", "cat.png") }
        assertTrue("storage didn't answer" in s3Drop.message.orEmpty(), s3Drop.message)
    }

    @Test
    fun `a lapsed login on storage scry says signed out, not bad S3 keys`() = live {
        ship.scryStatus = { io.ktor.http.HttpStatusCode.Forbidden }
        val e = assertFailsWith<UploadFailed> { repo.uploadImage(png, "image/png", "cat.png") }
        assertTrue("signed out" in e.message.orEmpty() && "keys" !in e.message.orEmpty(), e.message)
    }

    @Test
    fun `a ship without storage says no image storage set up`() = live {
        val e = assertFailsWith<UploadFailed> { repo.uploadImage(png, "image/png", "cat.png") }
        assertEquals("The upload didn't go through: this node has no image storage set up.", e.message)
    }

    @Test
    fun `a Tlon-hosted ship with its own bucket scries storage only once per upload`() = live {
        hosted()
        ownBucket()
        val answer = ship.answerApi
        ship.answerApi = { method, path, body -> if (method == "PUT" && path.startsWith("/pics/talon/")) "" else answer(method, path, body) }
        hostedRepo.uploadImage(png, "image/png", "cat.png")
        assertEquals(1, ship.scried.count { it == "storage/credentials" }, ship.scried.toString())
        assertEquals(1, ship.scried.count { it == "storage/configuration" }, ship.scried.toString())
    }
}
