package io.nisfeb.talon.urbit

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CallLoginTest {
    private var kept: String? = null
    private var writes = 0
    private val copy = CallLogin(read = { kept }, write = { kept = it; writes++ })
    private fun login(ship: String, cookie: String = "0v1") =
        SavedSession("https://ship.test", ship, "urbauth-$ship", cookie, "ship.test")

    @Test
    fun `the copy follows the active login and goes when it goes`() {
        copy.keep(login("~nec"))
        assertEquals(login("~nec"), copy.login())
        copy.keep(login("~nec"))
        assertEquals(1, writes, "nothing changed, nothing written")
        copy.keep(login("~nec", "0v2"))
        assertEquals("0v2", copy.login()?.cookieValue)
        copy.keep(login("~bud"))
        assertEquals("~bud", copy.login()?.ship)
        copy.keep(null)
        assertNull(kept, "signed out, no login is left behind")
        assertNull(copy.login())
    }

    @Test
    fun `a copy that cannot be read as a login is none`() {
        kept = "{"
        assertNull(copy.login())
    }
}
