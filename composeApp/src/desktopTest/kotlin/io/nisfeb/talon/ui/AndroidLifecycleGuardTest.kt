package io.nisfeb.talon.ui

import io.nisfeb.talon.call.RingIntents
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pass 2's Android services and lifecycle fixes (B3). The decisions are
 * common and tested there (NativeCallsTest's RingIntents, KeepAliveTest);
 * the wiring around them needs a phone, so it is guarded by reading the
 * source, as AndroidNoticesGuardTest does.
 */
class AndroidLifecycleGuardTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").exists() }
    private fun read(path: String) = File(root, path).readText()
    private val android = "composeApp/src/androidMain/kotlin/io/nisfeb/talon"
    private val manifest = read("composeApp/src/androidMain/AndroidManifest.xml")
    private val notifications = read("$android/Notifications.kt")
    private val activity = read("$android/MainActivity.kt")
    private val application = read("$android/TalonApplication.kt")
    private val talonApp = read("$android/ui/TalonApp.kt")

    // B3-1
    @Test
    fun `every notification opens Talon through the alias no other app can start`() {
        val alias = Regex("""<activity-alias[^>]*android:name="${Regex.escape(RingIntents.TAP_ALIAS)}"[^>]*>""").find(manifest)?.value
            ?: error("the notification alias is not declared")
        assertTrue("""android:exported="false"""" in alias, alias)
        assertTrue("""android:targetActivity="io.nisfeb.talon.MainActivity"""" in alias, alias)
        assertTrue(manifest.indexOf(alias) > manifest.indexOf("""android:name="io.nisfeb.talon.MainActivity""""), "an alias comes after its target")
        assertFalse("MainActivity::class" in notifications, "a notification opens the exported MainActivity")
        assertEquals(9, Regex("""tapIntent\(context\)""").findAll(notifications).count(), "a notification tap was added or lost")
        val redial = read("$android/call/TalonConnectionService.kt")
        assertTrue("Notifications.tapIntent(this)" in redial && "MainActivity::class" !in redial, "the telecom redial's call back no longer counts")
    }

    @Test
    fun `MainActivity acts on call extras only through the alias`() {
        val consume = activity.substringAfter("private fun consumeIntent(").substringBefore("\n    }\n")
        assertTrue("val trusted = callsTrusted(intent)" in consume, consume)
        assertTrue("if (trusted) {\n                pendingAnswerFrom.value = it" in consume, "an answer from any app")
        assertTrue("if (trusted) pendingCallBack.value = it" in consume, "a call back from any app")
        // Untrusted extras are still stripped, so the task's intent does not keep them.
        assertTrue("intent.removeExtra(Notifications.EXTRA_ANSWER_FROM)" in consume && "intent.removeExtra(Notifications.EXTRA_CALL_BACK)" in consume)
        val lock = activity.substringAfter("private fun showOverLockScreenIfRinging(").substringBefore("\n    }\n")
        assertTrue("!callsTrusted(intent)" in lock, "any app could show Talon over the lock screen")
        assertTrue("RingIntents.trusted(intent.component?.className)" in activity)
        // The Telecom call log's own call back is untouched.
        assertTrue("android.telecom.TelecomManager.ACTION_CALL_BACK" in consume)
    }

    // B3-3
    @Test
    fun `a ring heard over the stream with Talon behind posts its notification once`() {
        val effect = talonApp.substringAfter("LaunchedEffect(callState) {").substringBefore("\n        }\n")
        assertTrue("currentStateFlow.first { !it.isAtLeast(Lifecycle.State.STARTED) }" in effect, effect)
        assertTrue("Notifications.shownCall != id" in effect, "the push's notification is posted again")
        assertTrue("Notifications.showIncomingCall(" in effect && "forShip = loggedInShip" in effect, effect)
    }

    // B3-5
    @Test
    fun `a ring for another ship carries it and goes there first`() {
        val show = notifications.substringAfter("fun showIncomingCall(").substringBefore("\n    }\n")
        assertTrue("if (forShip != null) putExtra(EXTRA_FOR_SHIP, forShip)" in show, show)
        assertTrue("showIncomingCall(context, from, eventId, name, forShip = patp)" in read("$android/notify/TalonMessagingReceiver.kt"))
        assertTrue("RingIntents.shipToSwitch(it, app.activeShipFlow.value, app.allShipsFlow.value)" in activity)
        assertTrue("LaunchedEffect(callController, initialAnswerFrom, initialAnswerCallId)" in talonApp, "the answer waits on the old ship's controller")
    }

    // B3-6 and B3-15
    @Test
    fun `the service and the catch-up worker follow the stream alone`() {
        val dispose = talonApp.substringAfter("// Mail polls only while this screen lives").substringBefore("\n    }\n")
        assertTrue("onDispose { if (!TalonSyncService.streamNeeded(app)) TalonSyncService.stop(context) }" in dispose, dispose)
        val stream = read("$android/TalonSyncService.kt").substringAfter("fun streamNeeded(").substringBefore("\n        }\n")
        assertTrue("mailNeedsProcess" !in stream, "mail counts after the screen is gone")
        val worker = read("$android/CatchUpWorker.kt").substringAfter("fun follow(").substringBefore("\n        }\n")
        assertTrue("if (TalonSyncService.streamNeeded(app)) schedule(app) else cancel(app)" in worker, worker)
        assertTrue("CatchUpWorker.follow(this)" in application && "CatchUpWorker.schedule(this)" !in application)
        assertTrue("CatchUpWorker.follow(app)" in talonApp && "CatchUpWorker.cancel(context)" in talonApp)
    }

    // B3-7
    @Test
    fun `Orrery off stops the leave poll`() {
        val stop = read("$android/orrery/LeaveAlarm.kt").substringAfter("fun stop(ctx: Context) {").substringBefore("\n    }\n")
        assertTrue("cancelUniqueWork(WORK_POLL)" in stop && "clear(ctx)" in stop, stop)
        assertTrue("else runCatching { io.nisfeb.talon.orrery.LeaveAlarm.stop(this) }" in application)
        val gate = talonApp.substringAfter("LaunchedEffect(orreryGate == true) {").substringBefore("\n    }\n")
        assertTrue("LeaveAlarm.schedule(app)" in gate && "LeaveAlarm.stop(app)" in gate, gate)
    }

    // Implicit state machines, 2026-11-07: the observer kept the first
    // ship's repos, so after a switch the new ones polled in the background.
    @Test
    fun `the foreground observer follows each ship's repos`() {
        assertTrue("DisposableEffect(mailRepo, calendarRepo, orreryRepo) {\n        val lifecycle = ProcessLifecycleOwner.get().lifecycle" in talonApp)
        assertFalse("DisposableEffect(Unit) {\n        val lifecycle = ProcessLifecycleOwner.get().lifecycle" in talonApp)
    }

    // Orrery turned off on another device: the workers sent on until the app was opened.
    @Test
    fun `Orrery off stops location and health sends from the background`() {
        for ((file, send, stop) in listOf(
            Triple("orrery/LocationWatch.kt", "sendLocation(", "LocationWatch.set(applicationContext, false)"),
            Triple("orrery/HealthWatch.kt", "sendHealth(", "HealthWatch.set(app, false)"),
        )) {
            val work = read("$android/$file").substringAfter("override suspend fun doWork(): Result {")
            val gate = work.indexOf("if (!app.aiSettings.state.value.orreryOn()) {")
            val sent = work.indexOf(send)
            assertTrue(gate in 0 until sent, "$file sends before it asks whether Orrery is on")
            assertTrue(stop in work.substring(gate, sent), "$file does not stop itself when Orrery is off")
        }
    }

    // A ring's notification for another ship switched without the
    // drawer's reset: the old ship's chat stayed open on the new one.
    @Test
    fun `every ship switch puts the old ship's chat down before the deep link opens its own`() {
        val reset = talonApp.indexOf("LaunchedEffect(loggedInShip) {\n        if (loggedInShip != navShip) {\n            if (navShip != null) closeSections()")
        val deepLink = talonApp.indexOf("LaunchedEffect(\n        initialForShip,")
        assertTrue(reset >= 0, "no reset on a ship switch")
        assertTrue(reset < deepLink, "the reset runs after the deep link, and wipes what it opened")
        val close = talonApp.substringAfter("fun closeSections() {").substringBefore("\n    }\n")
        assertTrue("openWhom = null" in close && "openThread = null" in close && "sections.closeAll()" in close, close)
    }

    // The Assistant is drawn over Settings on Android: Top up opened it out of sight.
    @Test
    fun `Top up from the Assistant puts it down so Settings shows`() {
        assertTrue("onTopUp = { assistantOpen = false; openTopUp() }" in talonApp)
    }

    // B3-8
    @Test
    fun `an update starts the stream as a reboot does`() {
        val boot = manifest.substringAfter("""android:name="io.nisfeb.talon.BootReceiver"""").substringBefore("</receiver>")
        assertTrue("android.intent.action.MY_PACKAGE_REPLACED" in boot, boot)
        val receiver = read("$android/BootReceiver.kt")
        assertTrue("Intent.ACTION_MY_PACKAGE_REPLACED," in receiver)
        assertTrue("if (intent.action != Intent.ACTION_TIMEZONE_CHANGED) TalonSyncService.startIfNeeded(app)" in receiver)
    }

    // B3-9
    @Test
    fun `retired channels are deleted and nothing posts to them`() {
        for (id in listOf("watchwords", "calls", "daily-digest")) {
            assertTrue("mgr.deleteNotificationChannel(\"$id\")" in notifications, id)
            val uses = File(root, "composeApp/src/androidMain").walk().filter { it.extension == "kt" }
                .sumOf { f -> Regex("\"${Regex.escape(id)}\"").findAll(f.readText()).count() }
            assertEquals(1, uses, "\"$id\" is used again in androidMain")
        }
    }

    // B3-11, B3-13, B3-14
    @Test
    fun `ship pushes follow the active ship and the app scope survives a throw`() {
        for (fn in listOf("fun switchShip(", "fun signOutActive(", "fun forgetShip(", "fun onShipLoggedIn(")) {
            val body = application.substringAfter(fn).substringBefore("\n    }\n")
            assertTrue("ensureShipPushes()" in body, "$fn leaves the new ship without its pushes")
        }
        assertTrue("SupervisorJob() + Dispatchers.IO + io.nisfeb.talon.util.backgroundExceptionHandler" in application)
        val shortcuts = read("$android/ShortcutsPublisher.kt")
        assertTrue("putExtra(Notifications.EXTRA_FOR_SHIP, ship)" in shortcuts)
        assertTrue("ShortcutsPublisher(this, db, ship)" in application)
    }

    // Orrery 110's nag about a late high action: its own loud channel, the
    // action's own slot, and the Late card's buttons, which only Talon can
    // press. What each button sends is common (OrreryLateTest).
    @Test
    fun `a late nag is loud and carries Done and Snooze 1 h that only Talon can press`() {
        val ensure = notifications.substringAfter("fun ensureChannel(").substringBefore("\n    }\n")
        assertTrue("NotificationChannel(CHANNEL_LATE, \"Late\", NotificationManager.IMPORTANCE_HIGH)" in ensure, ensure)
        val push = notifications.substringAfter("fun showShipPush(").substringBefore("\n    }\n")
        assertTrue("late = io.nisfeb.talon.orrery.isOverdueTag(push.tag)" in push, push)
        val show = notifications.substringAfter("fun showAction(").substringBefore("\n    }\n")
        assertTrue("if (late) CHANNEL_LATE else CHANNEL_ORRERY" in show && "setOnlyAlertOnce(quiet)" in show, show)
        assertTrue("LateMove.entries.forEach" in show && "OrreryLateReceiver.intent(context, actionId, title, move)" in show, show)
        val receiver = manifest.substringAfter("android:name=\"io.nisfeb.talon.OrreryLateReceiver\"").substringBefore("/>")
        assertTrue("android:exported=\"false\"" in receiver, receiver)
        val late = read("$android/OrreryLateReceiver.kt")
        assertTrue("val pending = goAsync()" in late && "app.appScope.launch" in late && "pending.finish()" in late, "on the app's scope")
        assertTrue(".lateMove(id, move)" in late && "Notifications.clearAction(app, id)" in late, "taken back when it went through")
        assertTrue("Notifications.showAction(app, id, title, failed, late = true, quiet = true)" in late, "what failed, in its place")
        assertTrue("PendingIntent.FLAG_IMMUTABLE" in late)
    }

    // ---- sneagan's decisions of 2026-10-18; what each decides is common ----

    // B3-2: shareStep (ShareStepTest); the staging, AppShellTest.
    @Test
    fun `a direct share waits in the composer and nothing posts before Send`() {
        val dispatch = talonApp.substringAfter("val dispatchShare: (ShareIntent, String, Boolean) -> Unit = dispatch@{").substringBefore("\n    }\n")
        assertTrue("io.nisfeb.talon.ui.ShareStep.Stage -> return@dispatch stageShare(share, whom)" in dispatch, dispatch)
        assertTrue("io.nisfeb.talon.ui.ShareStep.Pick -> return@dispatch" in dispatch, dispatch)
        val stage = talonApp.substringAfter("val stageShare: (ShareIntent, String) -> Unit = {").substringBefore("\n    }\n")
        assertTrue("SharedAttachments.put(whom," in stage, stage)
        for (sent in listOf("uploadImage", "sendImage", ".send(", "sendGalleryPost")) assertTrue(sent !in stage, "staging calls $sent")
        assertTrue("dispatchShare(share, target, true)" in talonApp, "the share sheet's chat is not marked direct")
        assertTrue("shareStep(target, share is ShareIntent.Text, direct = true) != io.nisfeb.talon.ui.ShareStep.Pick" in talonApp)
        assertTrue("dispatchShare(pendingShare, whom, false)" in talonApp, "the in-app pick is marked direct")
    }

    // B3-12: RingIntents.missedExtras (NativeCallsTest).
    @Test
    fun `a missed call's body opens the DM on its ship and Call back calls from there`() {
        val missed = notifications.substringAfter("fun showMissedCall(").substringBefore("\n    }\n")
        assertTrue(".setContentIntent(message)" in missed && ".setContentIntent(callBack)" !in missed, missed)
        assertTrue("missedExtras(io.nisfeb.talon.call.RingIntents.Missed.CallBack, from, forShip)" in missed, missed)
        assertTrue("missedExtras(io.nisfeb.talon.call.RingIntents.Missed.Open, from, forShip)" in missed, missed)
        assertTrue("putExtra(EXTRA_CALL_BACK" !in missed && "putExtra(EXTRA_OPEN_WHOM" !in missed, "a tap without its ship")
        assertTrue("showMissedCall(context, from, name, forShip)" in notifications && "shownCallForShip = forShip" in notifications)
        assertTrue("showMissedCall(app, who, contactMap.displayName(who), forShip = loggedInShip)" in talonApp)
        val consume = activity.substringAfter("private fun consumeIntent(").substringBefore("\n    }\n")
        assertTrue("val actsOnShip = ring || trusted &&" in consume && "if (actsOnShip) {" in consume, consume)
        assertTrue("intent.hasExtra(Notifications.EXTRA_CALL_BACK)" in consume)
        val callBack = talonApp.substringAfter("LaunchedEffect(callController, initialCallBack) {").substringBefore("\n            }\n")
        assertTrue("if (loggedInShip != app.activeShipFlow.value) return@LaunchedEffect" in callBack, "the old ship's controller calls back")
    }

    // B3-3: keepAliveNeeded (KeepAliveTest); the line shows only where the flag is on.
    @Test
    fun `without push Settings says calls ring only while Talon is open`() {
        assertTrue("actual val needsPushForBackgroundRing: Boolean = true" in read("$android/ui/Capabilities.android.kt"))
        assertTrue("actual val needsPushForBackgroundRing: Boolean = false" in read("composeApp/src/desktopMain/kotlin/io/nisfeb/talon/ui/Capabilities.desktop.kt"))
        assertTrue("actual val needsPushForBackgroundRing: Boolean = false" in read("composeApp/src/iosMain/kotlin/io/nisfeb/talon/ui/Capabilities.ios.kt"))
        val settings = read("composeApp/src/commonMain/kotlin/io/nisfeb/talon/ui/screens/SettingsScreen.kt")
        val tab = settings.substringAfter("if (safeTab == SettingsPage.Notifications) {").substringBefore("ShipNotificationsRow(relayConfig)")
        assertTrue("io.nisfeb.talon.ui.needsPushForBackgroundRing && noPush" in tab && "Without push, calls ring only while Groundwire is open." in tab, tab)
        // Push alone decides it: mail keeps the process, not a ring.
        assertTrue("keepAlive = noPush || mailAvailabilityState.value == io.nisfeb.talon.mail.MailAvailability.PRESENT" in talonApp)
        val noPush = talonApp.substringAfter("noPush = io.nisfeb.talon.notify.keepAliveNeeded(").substringBefore(")\n")
        assertTrue("mailNeedsProcess" !in noPush, noPush)
        assertTrue("noPush = noPush," in talonApp, "Settings is not told")
    }

    // B3-16: LapseNotices (LapseNoticesTest).
    @Test
    fun `a lapse heard with Talon behind posts a notice whose tap opens the form`() {
        val build = application.substringAfter("private fun buildShipScoped(").substringBefore("\n    }\n")
        assertTrue("lapseNotices.heard(ship, before, now, inFront)" in build, build)
        assertTrue("LapseStep.Post -> Notifications.showSignedOut(this@TalonApplication, ship)" in build)
        assertTrue("LapseStep.Clear -> Notifications.clearSignedOut(this@TalonApplication, ship)" in build)
        assertTrue("before = now" in build && "if (now || before != null) TalonSyncService.refresh(this@TalonApplication)" in build)
        assertTrue("currentStateFlow.value.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)" in build)
        val loggedIn = application.substringAfter("fun onShipLoggedIn(").substringBefore("\n    }\n")
        assertTrue("lapseNotices.signedIn(ship)" in loggedIn && "Notifications.clearSignedOut(this, ship)" in loggedIn, loggedIn)
        val show = notifications.substringAfter("fun showSignedOut(").substringBefore("\n    }\n")
        assertTrue("putExtra(EXTRA_SIGN_IN, ship)" in show && "putExtra(EXTRA_FOR_SHIP, ship)" in show, show)
        val consume = activity.substringAfter("private fun consumeIntent(").substringBefore("\n    }\n")
        assertTrue("if (trusted && it in app.allShipsFlow.value) io.nisfeb.talon.ui.screens.LoginLapses.lapsed(it)" in consume, consume)
        assertTrue("intent.hasExtra(Notifications.EXTRA_SIGN_IN)" in consume, "the tap does not go to its ship")
        val service = read("$android/TalonSyncService.kt")
        assertTrue("syncNoticeLine(signedOutOf)" in service && "if (!live) return" in service, "the line still says it is listening")
        assertTrue("live = true" in service && "live = false" in service)
    }

    // The dictation card drew in the brand palette whatever the app's
    // theme was (sneagan, 2026-10-18: "the voice assistant cards don't
    // follow the theme"). It draws in the app's theme, the window left
    // alone, as the app itself does through the same function.
    @Test
    fun `the dictation card draws in the app's own theme`() {
        val card = read("composeApp/src/androidMain/kotlin/io/nisfeb/talon/QuickDictationActivity.kt")
        assertTrue("TalonAppTheme(application as TalonApplication, paintWindow = false)" in card, "the card's theme")
        assertTrue("talonColors(" !in card, "not the brand palette")
        val main = read("composeApp/src/androidMain/kotlin/io/nisfeb/talon/MainActivity.kt")
        assertTrue("TalonAppTheme(app)" in main, "the app's theme, from the same function")
        val theme = read("composeApp/src/commonMain/kotlin/io/nisfeb/talon/ui/theme/Theme.kt")
        assertTrue("if (paintWindow) SystemBarsAppearance(" in theme, "a card leaves the window alone")
    }
}
