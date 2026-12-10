package io.nisfeb.talon.ui

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Guard test for iOS BGTaskScheduler Loops + NLEmbedding wiring.
 * Since iOS Swift/Kotlin-Native binaries only link on macOS CI (`ios-compile`),
 * this verifies the Swift/Kotlin/Info.plist contract stays in sync on Linux.
 */
class IosLoopsAndEmbeddingsGuardTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }
    private fun read(path: String) = File(root, path).readText()

    @Test
    fun `Info plist is valid XML with processing background mode and matching BGTask identifier`() {
        val plistFile = File(root, "iosApp/iosApp/Info.plist")
        val xml = plistFile.readText()
        // Parse with standard DOM XML parser (ignoring external Apple DTD fetch).
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        }
        factory.newDocumentBuilder().parse(plistFile)

        val scheduler = read("composeApp/src/iosMain/kotlin/io/nisfeb/talon/ai/IosLoopScheduler.kt")
        val taskId = "io.nisfeb.talon.loops.process"
        assertTrue("TASK_IDENTIFIER = \"$taskId\"" in scheduler, "IosLoopScheduler defines the task identifier")
        assertTrue("BGProcessingTaskRequest(" in scheduler, "IosLoopScheduler uses BGProcessingTaskRequest")
        assertTrue("requiresNetworkConnectivity = true" in scheduler, "BGProcessingTaskRequest requires network")
        assertTrue("<string>processing</string>" in xml, "UIBackgroundModes includes processing for BGProcessingTask")
        assertTrue("<key>BGTaskSchedulerPermittedIdentifiers</key>" in xml, "BGTaskSchedulerPermittedIdentifiers declared")
        assertTrue("<string>$taskId</string>" in xml, "Info.plist permits the exact task identifier")
    }

    @Test
    fun `Swift AppDelegate, MainViewController, Capabilities, and IosNotifier wire loops and embeddings`() {
        val swift = read("iosApp/iosApp/CallPush.swift")
        val mvc = read("composeApp/src/iosMain/kotlin/io/nisfeb/talon/MainViewController.kt")
        val caps = read("composeApp/src/iosMain/kotlin/io/nisfeb/talon/ui/Capabilities.ios.kt")
        val notifier = read("composeApp/src/iosMain/kotlin/io/nisfeb/talon/notify/IosNotifier.kt")
        val scheduler = read("composeApp/src/iosMain/kotlin/io/nisfeb/talon/ai/IosLoopScheduler.kt")

        assertTrue("IosLoopScheduler.shared.register()" in swift, "AppDelegate registers BGTaskScheduler at launch")
        assertTrue("loopScheduler = IosLoopScheduler" in mvc, "MainViewController wires IosLoopScheduler")
        assertTrue("onLiveShip = onLiveShip" in mvc, "MainViewController shares live DB/repo/session with IosLoopScheduler")
        assertTrue("IosSearchEmbedderClient(" in mvc, "MainViewController wires IosSearchEmbedderClient")
        assertTrue("actual val isOnDeviceAiSupported: Boolean = true" in caps, "iOS enables on-device embeddings")
        assertTrue("actual val isLoopsSupported: Boolean = true" in caps, "iOS enables Loops")
        assertTrue(
            "actual val isBackgroundSchedulingSupported: Boolean = false" in caps,
            "iOS keeps honest background-scheduling flag false until verified on locked physical iPhone",
        )
        assertTrue("orreryTools(" in scheduler, "IosLoopScheduler wires #145 read-only Orrery tools")
        assertTrue("LoopSchedule.planBackgroundRearm(" in scheduler, "IosLoopScheduler uses pure common rearm planner")
        assertTrue("key.startsWith(\"loop:\")" in notifier, "IosNotifier posts loop notifications locally")
    }
}
