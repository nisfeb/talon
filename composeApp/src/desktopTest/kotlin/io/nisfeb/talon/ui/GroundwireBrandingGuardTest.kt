package io.nisfeb.talon.ui

import io.nisfeb.talon.ai.AiSettings
import io.nisfeb.talon.call.IOS_SAVE_LOCATION_LABEL
import io.nisfeb.talon.call.IOS_SAVE_SUBFOLDER
import io.nisfeb.talon.call.iosSaveTargetPath
import io.nisfeb.talon.util.talonDownloadsDir
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Keeps the Groundwire white-label surface free of accidental "Talon" copy.
 *
 * Internal package/type names, protocol schemes (`talon://`), repo URLs
 * (`github.com/nisfeb/talon`), thread names, log tags, User-Agent headers,
 * iCalendar PRODIDs, the X11 WM class, desktop `packageName`, and on-ship
 * compatibility keys/hooks intentionally remain `Talon`/`talon`. Every
 * user-facing string literal, platform resource, and launcher display title
 * must use Groundwire.
 */
class GroundwireBrandingGuardTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }

    /**
     * Exact `(relativePath, literal)` pairs for non-user-facing technical,
     * protocol, or compatibility identifiers that intentionally contain
     * capitalized "Talon".
     */
    private val allowedCapitalizedTalonLiterals = setOf(
        // Thread names
        "composeApp/src/desktopMain/kotlin/io/nisfeb/talon/util/UiWatchdog.kt" to "Talon-ui-watchdog",
        "composeApp/src/desktopMain/kotlin/io/nisfeb/talon/compose/ExitPolicy.kt" to "Talon-exit-deadline",
        "composeApp/src/desktopMain/kotlin/io/nisfeb/talon/compose/ExitPolicy.kt" to "Talon-shutdown",
        "composeApp/src/desktopMain/kotlin/io/nisfeb/talon/compose/Main.kt" to "Talon-comet-start",
        "composeApp/src/desktopMain/kotlin/io/nisfeb/talon/ui/FileDropTarget.desktop.kt" to "Talon-drop-read",
        "composeApp/src/desktopMain/kotlin/io/nisfeb/talon/notify/SystemNotifier.kt" to "Talon-notify-clear",
        "composeApp/src/desktopMain/kotlin/io/nisfeb/talon/notify/SystemNotifier.kt" to "Talon-notify",
        // HTTP User-Agent headers & iCalendar PRODIDs
        "composeApp/src/desktopMain/kotlin/io/nisfeb/talon/update/DesktopUpdateInstaller.kt" to "Talon-UpdateInstaller",
        "composeApp/src/androidMain/kotlin/io/nisfeb/talon/update/UpdateInstaller.kt" to "Talon-UpdateInstaller",
        "composeApp/src/commonMain/kotlin/io/nisfeb/talon/update/HttpUpdateChecker.kt" to "Talon-UpdateChecker",
        "composeApp/src/commonMain/kotlin/io/nisfeb/talon/ai/UrlFetcher.kt" to "TalonAssistant/1.0 (+https://github.com/nisfeb/talon)",
        "composeApp/src/commonMain/kotlin/io/nisfeb/talon/urbit/LinkPreviewCache.kt" to "Mozilla/5.0 (Android; Talon) AppleWebKit/537.36",
        "composeApp/src/commonMain/kotlin/io/nisfeb/talon/calendar/EventShare.kt" to "PRODID:-//Talon//Calendar//EN",
        "composeApp/src/commonMain/kotlin/io/nisfeb/talon/ui/StoryRenderer.kt" to "PRODID:-//Talon//EN\\r\\n",
        // X11 WM class, properties comment, and Log tags
        "composeApp/src/desktopMain/kotlin/io/nisfeb/talon/compose/Main.kt" to "Talon",
        "composeApp/src/desktopMain/kotlin/io/nisfeb/talon/compose/Main.kt" to "Talon update check timestamp",
        "composeApp/src/androidMain/kotlin/io/nisfeb/talon/TalonApplication.kt" to "Talon",
        "composeApp/src/androidMain/kotlin/io/nisfeb/talon/TalonSyncService.kt" to "TalonSyncService",
        "composeApp/src/androidMain/kotlin/io/nisfeb/talon/call/TalonConnectionService.kt" to "TalonConnectionService",
        "composeApp/src/androidMain/kotlin/io/nisfeb/talon/call/TalonConnectionService.kt" to "TalonTelecom",
        "composeApp/src/androidMain/kotlin/io/nisfeb/talon/ui/TalonApp.kt" to "TalonApp",
        "composeApp/src/androidMain/kotlin/io/nisfeb/talon/ui/TalonApp.kt" to "TalonNav",
        "composeApp/src/androidMain/kotlin/io/nisfeb/talon/notify/TalonMessagingReceiver.kt" to "TalonMessagingReceiver",
        // Existing on-ship disappearing-messages hook name (ship already holds it)
        "composeApp/src/commonMain/kotlin/io/nisfeb/talon/urbit/Disappearing.kt" to "Talon disappearing messages",
    )

    private val standaloneTalon = Regex("""\bTalon\b""")

    /**
     * Linear-time scanner for Kotlin string literals (skipping line/block
     * comments and char literals) so long string literals never hit JVM regex
     * stack overflow.
     */
    private fun extractStringLiterals(source: String): List<Pair<Int, String>> {
        val out = mutableListOf<Pair<Int, String>>()
        val n = source.length
        var i = 0
        var line = 1
        while (i < n) {
            val c = source[i]
            when {
                c == '\n' -> {
                    line++
                    i++
                }
                c == '/' && i + 1 < n && source[i + 1] == '/' -> {
                    i += 2
                    while (i < n && source[i] != '\n') i++
                }
                c == '/' && i + 1 < n && source[i + 1] == '*' -> {
                    var depth = 1
                    i += 2
                    while (i < n && depth > 0) {
                        when {
                            source[i] == '\n' -> { line++; i++ }
                            source[i] == '/' && i + 1 < n && source[i + 1] == '*' -> { depth++; i += 2 }
                            source[i] == '*' && i + 1 < n && source[i + 1] == '/' -> { depth--; i += 2 }
                            else -> i++
                        }
                    }
                }
                c == '\'' -> {
                    i++
                    if (i < n && source[i] == '\\') i += 2 else if (i < n) i++
                    if (i < n && source[i] == '\'') i++
                }
                c == '"' && i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"' -> {
                    val startLine = line
                    i += 3
                    val start = i
                    while (i < n) {
                        if (source[i] == '"') {
                            var quotes = 0
                            while (i + quotes < n && source[i + quotes] == '"') quotes++
                            if (quotes >= 3) {
                                val contentEnd = i + quotes - 3
                                out += startLine to source.substring(start, contentEnd)
                                i += quotes
                                break
                            } else {
                                i += quotes
                            }
                        } else {
                            if (source[i] == '\n') line++
                            i++
                        }
                    }
                }
                c == '"' -> {
                    val startLine = line
                    i++
                    val start = i
                    while (i < n && source[i] != '"') {
                        if (source[i] == '\\' && i + 1 < n) {
                            if (source[i + 1] == '\n') line++
                            i += 2
                        } else {
                            if (source[i] == '\n') line++
                            i++
                        }
                    }
                    out += startLine to source.substring(start, i)
                    if (i < n) i++
                }
                else -> i++
            }
        }
        return out
    }

    @Test
    fun `no app or bridge source string literal leaks capitalized Talon copy`() {
        val dirs = listOf(
            "composeApp/src/commonMain",
            "composeApp/src/androidMain",
            "composeApp/src/desktopMain",
            "composeApp/src/iosMain",
            "bridge/src/main",
        )
        val violations = mutableListOf<String>()
        for (relDir in dirs) {
            val dir = File(root, relDir)
            if (!dir.exists()) continue
            for (file in dir.walkTopDown().filter { it.isFile && it.extension == "kt" }) {
                val rel = file.relativeTo(root).path
                for ((line, literal) in extractStringLiterals(file.readText())) {
                    // Strip ${...} code expressions (e.g. ${io.nisfeb.talon.TalonBuild.versionName})
                    val staticText = literal.replace(Regex("""\$\{[^}]*\}"""), "")
                        .replace(Regex("""\$[A-Za-z_][A-Za-z0-9_]*"""), "")
                    if (!standaloneTalon.containsMatchIn(staticText)) continue
                    if ((rel to literal) in allowedCapitalizedTalonLiterals) continue
                    violations += "$rel:$line: \"$literal\""
                }
            }
        }
        assertTrue(
            violations.isEmpty(),
            "Unexpected capitalized \"Talon\" string literals (use Groundwire for user-facing copy, " +
                "or allowlist technical identifiers with justification):\n" + violations.joinToString("\n"),
        )
    }

    @Test
    fun `runtime copy and save locations use Groundwire branding`() {
        assertEquals("Groundwire", talonDownloadsDir().name)
        assertEquals("groundwire-log.txt", BUG_REPORT_LOG_FILE)

        val invite = groundwireInviteMessage("~sampel-palnet")
        assertTrue("Groundwire" in invite, invite)
        assertFalse("Talon" in invite, invite)

        assertFalse("ship" in AiSettings.Provider.Reins.label.lowercase(), AiSettings.Provider.Reins.label)
        assertTrue("Groundwire node" in AiSettings.Feature.Agent.description, AiSettings.Feature.Agent.description)

        val trunk = SLASH_COMMANDS.single { it.name == "trunk" }
        assertTrue("Groundwire node" in trunk.description, trunk.description)
        assertFalse("ship" in trunk.description.lowercase(), trunk.description)
    }

    @Test
    fun `platform resources, packaging metadata, landing page, and privacy policy use Groundwire`() {
        val stringsXml = File(root, "composeApp/src/androidMain/res/values/strings.xml").readText()
        assertTrue("<string name=\"app_name\">Groundwire</string>" in stringsXml)
        assertFalse("Talon" in stringsXml)

        val xcconfig = File(root, "iosApp/Configuration/Config.xcconfig").readText()
        assertTrue("APP_NAME=Groundwire" in xcconfig)

        val infoPlist = File(root, "iosApp/iosApp/Info.plist").readText()
        val plistStrings = Regex("""<string>([^<]*)</string>""").findAll(infoPlist).map { it.groupValues[1] }.toList()
        for (s in plistStrings) {
            assertFalse(standaloneTalon.containsMatchIn(s), "Info.plist string contains Talon: $s")
            assertFalse("your own ship" in s || "your ship" in s, "Info.plist string says ship instead of Groundwire node: $s")
        }

        val appImageScript = File(root, "scripts/build-appimage.sh").readText()
        assertTrue("""APP_TITLE="Groundwire"""" in appImageScript)
        assertTrue("""APP_TITLE="Groundwire (${'$'}PROFILE)"""" in appImageScript)

        val gradleKts = File(root, "composeApp/build.gradle.kts").readText()
        assertTrue("""menuGroup = "Groundwire"""" in gradleKts)
        assertTrue("<key>CFBundleDisplayName</key>" in gradleKts)
        assertTrue("<string>Groundwire</string>" in gradleKts)

        val webHtml = File(root, "web/index.html").readText()
        assertTrue("<title>Groundwire: chat and calls for Urbit</title>" in webHtml)
        assertTrue("""<span class="wordmark">Groundwire</span>""" in webHtml)
        val visibleHtml = webHtml
            .replace(Regex("""href="[^"]*""""), "")
            .replace(Regex("""data-asset-pattern="[^"]*""""), "")
        assertFalse(standaloneTalon.containsMatchIn(visibleHtml), "web/index.html visible copy still mentions Talon")

        val privacyMd = File(root, "PRIVACY.md").readText()
        assertTrue("# Groundwire Privacy Policy" in privacyMd)
        assertFalse(standaloneTalon.containsMatchIn(privacyMd), "PRIVACY.md still mentions Talon")
    }

    @Test
    fun `iOS saveFile writes into Documents Groundwire subfolder rather than top-level Documents`() {
        assertEquals("Groundwire", IOS_SAVE_SUBFOLDER)
        assertEquals("the Files app, Groundwire, Groundwire folder", IOS_SAVE_LOCATION_LABEL)

        val docs = "/var/mobile/Containers/Data/Application/UUID/Documents"
        assertEquals(
            "$docs/Groundwire/ai_settings.json",
            iosSaveTargetPath(docs, "ai_settings", "json"),
            "mail attachment named ai_settings.json must stay out of top-level Documents",
        )
        assertEquals(
            "$docs/Groundwire/talon-_zod.db",
            iosSaveTargetPath("$docs/", "talon-_zod", "db"),
            "mail attachment named talon-_zod.db must stay out of top-level Documents",
        )
        val traversal = iosSaveTargetPath(docs, "../ai_settings", "x/../../ai_settings.json")
        assertTrue(traversal.startsWith("$docs/Groundwire/"), traversal)
        val leaf = traversal.removePrefix("$docs/Groundwire/")
        assertFalse('/' in leaf, "leaf must not contain path separators: $leaf")
        assertFalse(".." in leaf, "leaf must not contain parent traversal: $leaf")
        assertEquals("$docs/Groundwire/file.bin", iosSaveTargetPath(docs, "   ", ""))

        val iosSave = File(root, "composeApp/src/iosMain/kotlin/io/nisfeb/talon/call/RecordingSave.ios.kt").readText()
        assertTrue("iosSaveTargetPath(docs, name, extension)" in iosSave, "RecordingSave.ios.kt must resolve via iosSaveTargetPath")
        assertTrue("IOS_SAVE_LOCATION_LABEL" in iosSave, "RecordingSave.ios.kt must return IOS_SAVE_LOCATION_LABEL")
        assertFalse("docs.toPath()" in iosSave, "RecordingSave.ios.kt must not write directly to top-level Documents")
    }

    @Test
    fun `settings font helper still documents grubbery fonts without talon path`() {
        val settings = File(root, "composeApp/src/commonMain/kotlin/io/nisfeb/talon/ui/screens/SettingsScreen.kt").readText()
        assertTrue("added through your node's grubbery page is offered too." in settings)
        assertFalse("talon/fonts" in settings)
    }
}
