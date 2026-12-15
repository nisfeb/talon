package io.nisfeb.talon.ui

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Guard test for friend-invite platform wiring (iOS Contacts import,
 * iOS share sheet, Info.plist usage string, Capabilities flags, and
 * shell wiring for Infinitum SMS invites).
 *
 * Since iOS Kotlin/Native binaries only link on macOS CI (`ios-compile`),
 * this keeps the iOS/Android/Desktop contract verified on Linux.
 */
class IosContactsInviteGuardTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }
    private fun read(path: String) = File(root, path).readText()

    @Test
    fun `Info plist is valid XML with NSContactsUsageDescription`() {
        val plistFile = File(root, "iosApp/iosApp/Info.plist")
        val xml = plistFile.readText()
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        }
        factory.newDocumentBuilder().parse(plistFile)

        assertTrue("<key>NSContactsUsageDescription</key>" in xml, "Info.plist declares NSContactsUsageDescription")
        assertTrue("never uploaded" in xml, "NSContactsUsageDescription explains contacts stay on device")
    }

    @Test
    fun `Capabilities registry and all three platform actuals declare isDeviceContactsImportSupported`() {
        val common = read("composeApp/src/commonMain/kotlin/io/nisfeb/talon/ui/Capabilities.kt")
        val ios = read("composeApp/src/iosMain/kotlin/io/nisfeb/talon/ui/Capabilities.ios.kt")
        val android = read("composeApp/src/androidMain/kotlin/io/nisfeb/talon/ui/Capabilities.android.kt")
        val desktop = read("composeApp/src/desktopMain/kotlin/io/nisfeb/talon/ui/Capabilities.desktop.kt")

        assertTrue("- isDeviceContactsImportSupported" in common, "Capabilities.kt top registry documents flag")
        assertTrue("expect val isDeviceContactsImportSupported: Boolean" in common)
        assertTrue("actual val isDeviceContactsImportSupported: Boolean = true" in ios)
        assertTrue("actual val isDeviceContactsImportSupported: Boolean = false" in android)
        assertTrue("actual val isDeviceContactsImportSupported: Boolean = false" in desktop)
    }

    @Test
    fun `iOS MainViewController, Contacts importer, TextSharer, and both shells wire friend invites`() {
        val mvc = read("composeApp/src/iosMain/kotlin/io/nisfeb/talon/MainViewController.kt")
        val importer = read("composeApp/src/iosMain/kotlin/io/nisfeb/talon/ui/IosDeviceContactsImporter.kt")
        val sharer = read("composeApp/src/iosMain/kotlin/io/nisfeb/talon/ui/IosTextSharer.kt")
        val app = read("composeApp/src/commonMain/kotlin/io/nisfeb/talon/compose/App.kt")
        val talonApp = read("composeApp/src/androidMain/kotlin/io/nisfeb/talon/ui/TalonApp.kt")
        val talonApplication = read("composeApp/src/androidMain/kotlin/io/nisfeb/talon/TalonApplication.kt")
        val privacy = read("PRIVACY.md")

        assertTrue("LocalDeviceContactsImporter provides contactsImporter" in mvc)
        assertTrue("LocalTextSharer provides textSharer" in mvc)
        assertTrue("CNAuthorizationStatusLimited" in importer, "handles iOS 18+ limited contacts access")
        assertTrue("dispatch_get_global_queue" in importer, "enumerates CNContactStore off the main queue")
        assertTrue("formatIosContactName(" in importer, "delegates name formatting to tested common helper")
        assertTrue("normalizeDeviceContacts(" in importer, "delegates normalization to tested common helper")
        assertTrue("popoverPresentationController" in sharer, "anchors UIActivityViewController on iPad")
        assertTrue("LocalFriendInviteService provides friendInviteService" in app)
        assertTrue("LocalFriendInviteService provides friendInviteService" in talonApp)
        assertTrue(
            "SecureInfinitumPortalSessionStore(ship = session.shipName)" in app,
            "App() scopes Infinitum portal session storage per ship",
        )
        assertTrue(
            "SecureInfinitumPortalSessionStore(ship = loggedInShip)" in talonApp,
            "TalonApp() scopes Infinitum portal session storage per ship",
        )
        assertTrue(
            "DisposableEffect(ownedFriendInviteClient)" in app && "ownedFriendInviteClient?.close()" in app,
            "App() closes owned InfinitumSmsInviteClient on disposal",
        )
        assertTrue(
            "DisposableEffect(ownedFriendInviteClient)" in talonApp && "ownedFriendInviteClient?.close()" in talonApp,
            "TalonApp() closes owned InfinitumSmsInviteClient on disposal",
        )
        assertTrue("SecureInfinitumPortalSessionStore.clearForShip(" in app, "App() clears Infinitum cookie on sign-out")
        assertTrue("SecureInfinitumPortalSessionStore.clearForShip(" in talonApplication, "TalonApplication clears Infinitum cookie on sign-out")
        assertTrue("portal.infinitum.systems" in privacy, "PRIVACY.md discloses Infinitum SMS invite service")
    }
}
