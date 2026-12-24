package io.nisfeb.talon.ui

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * iOS's back swipe failed about half the time (2026-10-28): Talon's own
 * edge strip lost the outer edge to Compose's native recognizer, which
 * had no handler. Back is now Compose's navigation events on iOS, with a
 * swipe of our own past the edge. Neither gesture runs on desktop, so
 * the wiring is guarded by its source (BackDepthTest runs the count).
 */
class BackStackGuardTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }
    private fun read(path: String) = File(root, path).readText()

    @Test
    fun `iOS back is Compose's own edge swipe, and the strip is gone`() {
        val actual = read("composeApp/src/iosMain/kotlin/io/nisfeb/talon/ui/PlatformBackHandler.ios.kt")
        assertTrue("NavigationBackHandler(" in actual && "isBackEnabled = enabled" in actual, actual)
        val completed = actual.substringAfter("onBackCompleted = {").substringBefore("},")
        assertTrue("IosBackSwipe.done()" in completed && "onBack()" in completed, completed)
        assertTrue("onBackCancelled = { IosBackSwipe.settle() }" in actual, "a swipe let go short of the mark springs back")
        assertTrue("BackDepth.Count(enabled)" in actual)
        assertTrue("IosBackSwipe.follow(swipe.latestEvent.progress)" in actual, "the screen follows its own handler's swipe")
        val root = read("composeApp/src/iosMain/kotlin/io/nisfeb/talon/MainViewController.kt")
        assertFalse("detectHorizontalDragGestures" in root || "EDGE_SWIPE" in root, "a strip of our own takes touches from the native recognizer")
        assertTrue("IosBackSwipeHost(themePreference)" in root)
    }

    @Test
    fun `iOS's swipe from anywhere leaves the edge to iOS and does nothing at the top`() {
        val host = read("composeApp/src/iosMain/kotlin/io/nisfeb/talon/ui/IosBackSwipe.kt")
        // One swipe never starts two backs: the edge band is the native recognizer's.
        assertTrue("down.position.x < EDGE_BAND.toPx()" in host && "private val EDGE_BAND = 32.dp" in host)
        assertTrue("BackDepth.depth == 0" in host, "at the top there is nowhere to go back to")
        assertTrue("DirectNavigationEventInput()" in host && "dispatcher?.addInput(input)" in host, "it goes through the same dispatcher as iOS's own")
        // Read the finger before the layer moves the screen, or the screen chases its own offset.
        val reads = host.indexOf(".swipeBackAnywhere(input, width)")
        assertTrue(reads >= 0 && reads < host.indexOf(".graphicsLayer { translationX"))
        assertTrue("backSwipeCommits(" in host)
    }

    // A phone's Settings page goes back to its list before Settings is left.
    // The screen's handler is composed inside the shell's section, so it is
    // registered after the shell's and wins.
    @Test
    fun `Settings' own back handler leaves a page for the list before the section is left`() {
        val screen = read("composeApp/src/commonMain/kotlin/io/nisfeb/talon/ui/screens/SettingsScreen.kt")
        assertTrue("PlatformBackHandler(enabled = !wide && nav.page != null) { nav.back() }" in screen)
    }

    // Back closes Settings' search before a page or the section is left, so its
    // handler is registered after the page's.
    @Test
    fun `Settings' search closes before a page does`() {
        val screen = read("composeApp/src/commonMain/kotlin/io/nisfeb/talon/ui/screens/SettingsScreen.kt")
        val page = screen.indexOf("PlatformBackHandler(enabled = !wide && nav.page != null)")
        val search = screen.indexOf("PlatformBackHandler(enabled = searchOpen || query.isNotEmpty())")
        assertTrue(page in 0 until search, "the search handler comes after the page's")
    }

    // Group settings is a short page with rows. Back leaves a row's page for it,
    // and the handler sits inside the screen, so after the shell's.
    @Test
    fun `the group settings handler is registered inside GroupAdminScreen after the shell's`() {
        val screen = read("composeApp/src/commonMain/kotlin/io/nisfeb/talon/ui/screens/GroupAdminScreen.kt")
        assertTrue("PlatformBackHandler(enabled = page != null) { page = null }" in screen)
        assertTrue("{ if (page != null) page = null else onBack() }" in screen, "the arrow does the same")
    }

    @Test
    fun `every Android back handler goes through PlatformBackHandler`() {
        // SectionFlagsGuardTest and the order checks below read only those.
        val app = read("composeApp/src/androidMain/kotlin/io/nisfeb/talon/ui/TalonApp.kt")
        assertFalse(Regex("""(?<!Platform)BackHandler\(""").containsMatchIn(app), "TalonApp calls androidx's BackHandler directly")
    }

    @Test
    fun `an open ship picker is shut by back, not the screen under it`() {
        val app = read("composeApp/src/commonMain/kotlin/io/nisfeb/talon/compose/App.kt")
        assertTrue("if (drawerState.isOpen) io.nisfeb.talon.ui.PlatformBackHandler { drawerScope.launch { drawerState.close() } }" in app)
    }

    // The last enabled handler wins, so one drawn over another must come
    // after it. Android's Info and media-list handlers came before the
    // chat's: back over Info closed the chat hidden under it, and the
    // next went two levels up (sneagan, 2026-10-29). App.kt had them in
    // order; both shells are held to it here.
    @Test
    fun `back over Info and its media lists closes them, not the chat under them`() {
        fun assertAfter(source: String, shell: String, over: String, under: String) {
            val o = source.indexOf(over)
            val u = source.indexOf(under)
            assertTrue(o >= 0 && u >= 0, "$shell: a handler is missing: ${if (o < 0) over else under}")
            assertTrue(o > u, "$shell: \"$over\" is registered before \"$under\", which it is drawn over")
        }
        val shells = mapOf(
            "TalonApp" to (read("composeApp/src/androidMain/kotlin/io/nisfeb/talon/ui/TalonApp.kt") to
                "PlatformBackHandler(enabled = openThread == null && openWhom != null"),
            "App" to (read("composeApp/src/commonMain/kotlin/io/nisfeb/talon/compose/App.kt") to
                "PlatformBackHandler(enabled = openChat != null && openThreadParent == null)"),
        )
        for ((shell, pair) in shells) {
            val (source, chat) = pair
            for (over in listOf("PlatformBackHandler(enabled = groupInfoDrilldown != null", "PlatformBackHandler(enabled = groupInfoOpenFor != null")) {
                assertAfter(source, shell, over, chat)
                assertAfter(source, shell, over, "PlatformBackHandler(enabled = openNoteId != null")
            }
        }
    }

    // The same rule for a notebook or gallery post and its compose:
    // Android registered them before the chat's handler, so back from a
    // post closed the whole channel.
    @Test
    fun `back from a notebook or gallery post closes the post, not the channel`() {
        val shells = mapOf(
            "TalonApp" to (read("composeApp/src/androidMain/kotlin/io/nisfeb/talon/ui/TalonApp.kt") to
                "PlatformBackHandler(enabled = openThread == null && openWhom != null"),
            "App" to (read("composeApp/src/commonMain/kotlin/io/nisfeb/talon/compose/App.kt") to
                "PlatformBackHandler(enabled = openChat != null && openThreadParent == null)"),
        )
        for ((shell, pair) in shells) {
            val (source, chat) = pair
            val c = source.indexOf(chat)
            assertTrue(c >= 0, "$shell: the chat's back handler is missing")
            for (post in listOf("openNotebookPostId != null", "notebookComposeOpen", "openGalleryPostId != null", "galleryComposeOpen")) {
                val at = Regex("""PlatformBackHandler\(\s*enabled = """ + Regex.escape(post)).find(source)?.range?.first ?: -1
                assertTrue(at >= 0, "$shell: no back handler for $post")
                assertTrue(at > c, "$shell: the handler for $post is registered before the chat's, so back closes the channel")
            }
            // Compose is drawn over the post, so the post's handler waits while it is open.
            assertTrue("enabled = openNotebookPostId != null && !notebookComposeOpen" in source, shell)
            assertTrue("enabled = openGalleryPostId != null && !galleryComposeOpen" in source, shell)
        }
    }
}
