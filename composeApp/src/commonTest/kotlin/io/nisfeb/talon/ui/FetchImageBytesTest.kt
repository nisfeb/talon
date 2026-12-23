package io.nisfeb.talon.ui

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.nisfeb.talon.util.DEFAULT_USER_AGENT
import io.nisfeb.talon.util.createImageKtorHttpClient
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** The fetch half of iOS's image save (the Photos half is device wiring, untested here). */
class FetchImageBytesTest {
    private fun http(status: HttpStatusCode, body: ByteArray) = HttpClient(MockEngine { respond(body, status) })

    @Test
    fun `an image's bytes come back as they are and request sends Groundwire User-Agent`() = runTest {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
        var seenUa: String? = null
        val client = HttpClient(
            MockEngine { req ->
                seenUa = req.headers[HttpHeaders.UserAgent]
                respond(png, HttpStatusCode.OK)
            },
        )
        assertContentEquals(png, fetchImageBytes(client, "https://s3.test/a.png").getOrThrow())
        assertEquals(DEFAULT_USER_AGENT, seenUa)
    }

    @Test
    fun `createImageKtorHttpClient sends Groundwire User-Agent`() = runTest {
        var seenUa: String? = null
        val client = createImageKtorHttpClient(
            object : io.ktor.client.engine.HttpClientEngineFactory<io.ktor.client.engine.mock.MockEngineConfig> {
                override fun create(block: io.ktor.client.engine.mock.MockEngineConfig.() -> Unit) =
                    MockEngine { req ->
                        seenUa = req.headers[HttpHeaders.UserAgent]
                        respond(byteArrayOf(1), HttpStatusCode.OK)
                    }
            },
        )
        try {
            client.get("https://s3.test/a.png")
            assertEquals(DEFAULT_USER_AGENT, seenUa)
        } finally {
            client.close()
        }
    }

    @Test
    fun `a refusal or an empty answer is said in words, without the raw reply`() = runTest {
        val gone = fetchImageBytes(http(HttpStatusCode.Forbidden, "<Error>AccessDenied</Error>".encodeToByteArray()), "https://s3.test/a.png")
        assertEquals("Couldn't download the image: The server answered 403.", gone.exceptionOrNull()?.message)
        val empty = fetchImageBytes(http(HttpStatusCode.OK, ByteArray(0)), "https://s3.test/a.png")
        assertEquals("Couldn't download the image: The image was empty.", empty.exceptionOrNull()?.message)
    }
}
