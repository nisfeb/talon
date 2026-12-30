package io.nisfeb.talon.ui

import androidx.compose.ui.platform.UriHandler
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class UrbAwareUriHandlerTest {

    private class RecordingDelegate : UriHandler {
        var opened: String? = null
        override fun openUri(uri: String) { opened = uri }
    }

    @Test
    fun routesUrbToHandlerNotDelegate() {
        val delegate = RecordingDelegate()
        var urb: String? = null
        val h = UrbAwareUriHandler(delegate) { urb = it }

        h.openUri("urb://~sampel-palnet/notes/x")

        assertEquals("urb://~sampel-palnet/notes/x", urb)
        assertNull(delegate.opened, "urb:// must not reach the platform handler (would open the browser on desktop)")
    }

    @Test
    fun delegatesHttpLinks() {
        val delegate = RecordingDelegate()
        var urb: String? = null
        val h = UrbAwareUriHandler(delegate) { urb = it }

        h.openUri("https://urbit.org")

        assertEquals("https://urbit.org", delegate.opened)
        assertNull(urb, "http(s) must go to the platform handler, not the urb launcher")
    }

    // A furum page on the sharer's ship refuses the reader's cookie, so a
    // furum link, page or shorthand, opens on the reader's own ship.
    @Test
    fun routesFurumToHandlerNotDelegate() {
        listOf("https://sharer.io/apps/furum/b/~zod/cats/7", "f/~zod/cats").forEach { link ->
            val delegate = RecordingDelegate()
            var urb: String? = null
            UrbAwareUriHandler(delegate) { urb = it }.openUri(link)
            assertEquals(link, urb)
            assertNull(delegate.opened, link)
        }
        val delegate = RecordingDelegate()
        UrbAwareUriHandler(delegate) { error("not furum") }.openUri("https://sharer.io/apps/furum/about")
        assertEquals("https://sharer.io/apps/furum/about", delegate.opened)
    }

    @Test
    fun routesAGlurffToHandlerAndTheRestOfItsSiteToDelegate() {
        val link = "https://glurff.com/~ref%5Bnote-~2026.12.30..17.24.55..1351%7C~minder-folden%5D"
        val delegate = RecordingDelegate()
        var urb: String? = null
        UrbAwareUriHandler(delegate) { urb = it }.openUri(link)
        assertEquals(link, urb)
        assertNull(delegate.opened)
        UrbAwareUriHandler(delegate) { error("not a Glurff") }.openUri("https://glurff.com/guest/")
        assertEquals("https://glurff.com/guest/", delegate.opened)
    }
}
