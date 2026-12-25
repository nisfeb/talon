package io.nisfeb.talon.update

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "users are reporting that the desktop client is not prompting them
 * upgrade and it is not upgrading itself." Desktop asked only at launch,
 * and Talon lives in the tray for days.
 */
class UpdateRecheckTest {
    private fun manifest(code: Int) = """{"versionCode":$code,"versionName":"1.8.$code","url":"https://example.test/t.apk",
        "sha256":"${"a".repeat(64)}","minSdk":26}"""

    @Test
    fun a_release_that_comes_out_while_the_app_runs_is_offered() = runTest {
        var published: String? = null
        var asked = 0
        val checker = object : UpdateChecker {
            override suspend fun check(): UpdateManifest? { asked++; return published?.let(UpdateManifest::parse) }
        }
        val offered = mutableListOf<Int>()
        val running = launch { keepCheckingForUpdates(checker, UPDATE_RECHECK_MS) { offered += it.versionCode } }
        runCurrent()
        assertEquals(1, asked, "asked at launch")
        published = manifest(442) // released an hour later, the app still open
        advanceTimeBy(UPDATE_RECHECK_MS + 1)
        runCurrent()
        assertEquals(listOf(442), offered)
        running.cancel()
    }

    @Test
    fun the_network_is_asked_only_as_often_as_the_throttle_allows() = runTest {
        var requests = 0
        var clock = 10 * UPDATE_MIN_INTERVAL_MS
        var last = 0L
        val checker = HttpUpdateChecker(
            http = HttpClient(MockEngine { requests++; respond(manifest(441), HttpStatusCode.OK) }),
            url = "https://example.test/latest.json",
            now = { clock },
            lastCheckedAtMs = { last },
            recordCheckedAt = { last = it },
            minIntervalMs = UPDATE_MIN_INTERVAL_MS,
        )
        assertTrue(checker.check() != null)
        clock += UPDATE_RECHECK_MS
        assertEquals(null, checker.check(), "an hour on: not asked again")
        clock += UPDATE_MIN_INTERVAL_MS
        assertTrue(checker.check() != null)
        assertEquals(2, requests)
    }

    @Test
    fun cached_manifest_is_returned_within_throttle_window_and_checkNow_bypasses_throttle() = runTest {
        var requests = 0
        var clock = 10 * UPDATE_MIN_INTERVAL_MS
        var last = 0L
        var cached: String? = null
        var servedCode = 441
        val checker = HttpUpdateChecker(
            http = HttpClient(MockEngine { requests++; respond(manifest(servedCode), HttpStatusCode.OK) }),
            url = "https://example.test/latest.json",
            now = { clock },
            lastCheckedAtMs = { last },
            recordCheckedAt = { last = it },
            minIntervalMs = UPDATE_MIN_INTERVAL_MS,
            readCachedManifest = { cached },
            writeCachedManifest = { cached = it },
        )
        assertEquals(441, checker.check()?.versionCode)
        assertEquals(1, requests)

        // Within the 6-hour throttle window (e.g. after an app restart),
        // check() serves the cached manifest without touching the network.
        clock += UPDATE_RECHECK_MS
        assertEquals(441, checker.check()?.versionCode)
        assertEquals(1, requests)

        // Manual checkNow() bypasses the throttle and refreshes the cache.
        servedCode = 442
        assertEquals(442, checker.checkNow()?.versionCode)
        assertEquals(2, requests)
        assertEquals(442, checker.check()?.versionCode)
        assertEquals(2, requests)
    }

    @Test
    fun dismiss_keeps_latestManifest_suppresses_same_version_and_allows_manual_recheck() = runTest {
        val m1 = UpdateManifest.parse(manifest(450))!!
        val m2 = UpdateManifest.parse(manifest(451))!!
        var served: UpdateManifest? = m1
        val checker = object : UpdateChecker {
            override suspend fun check(): UpdateManifest? = served
            override suspend fun checkNow(): UpdateManifest? = served
        }
        val state = UpdateState(
            scope = this,
            runtime = StaticUpdateRuntime(versionCode = 440),
            installer = NoopUpdateInstallerHook(),
            checker = checker,
        )

        state.onManifest(m1)
        assertIs<UpdateStatus.Available>(state.status.value)
        assertEquals(450, state.latestManifest.value?.versionCode)

        // Dismissing hides the banner, keeps latestManifest for Settings → About,
        // and suppresses repeated periodic prompts for the same version.
        state.dismiss()
        assertIs<UpdateStatus.Idle>(state.status.value)
        assertEquals(450, state.latestManifest.value?.versionCode)
        state.onManifest(m1)
        assertIs<UpdateStatus.Idle>(state.status.value)

        // Manual checkNow() re-surfaces even the previously dismissed version.
        state.checkNow()
        testScheduler.advanceUntilIdle()
        // Wait briefly for Dispatchers.Default/ioDispatcher completion in real-clock runs
        val deadline = kotlin.time.TimeSource.Monotonic.markNow() + kotlin.time.Duration.parse("5s")
        while (state.checkResult.value is UpdateCheckResult.Checking && !deadline.hasPassedNow()) {
            kotlinx.coroutines.yield()
        }
        assertIs<UpdateCheckResult.Available>(state.checkResult.value)
        assertIs<UpdateStatus.Available>(state.status.value)

        // Dismissing m1 still lets a strictly newer release (m2) pop the banner.
        state.dismiss()
        assertIs<UpdateStatus.Idle>(state.status.value)
        state.onManifest(m2)
        val avail = assertIs<UpdateStatus.Available>(state.status.value)
        assertEquals(451, avail.manifest.versionCode)
    }

    @Test
    fun checkNow_reports_up_to_date_and_failure() = runTest {
        val current = UpdateManifest.parse(manifest(440))!!
        var served: UpdateManifest? = current
        val checker = object : UpdateChecker {
            override suspend fun check(): UpdateManifest? = served
            override suspend fun checkNow(): UpdateManifest? = served
        }
        val state = UpdateState(
            scope = this,
            runtime = StaticUpdateRuntime(versionCode = 440),
            installer = NoopUpdateInstallerHook(),
            checker = checker,
        )

        state.checkNow()
        val d1 = kotlin.time.TimeSource.Monotonic.markNow() + kotlin.time.Duration.parse("5s")
        while (state.checkResult.value is UpdateCheckResult.Checking && !d1.hasPassedNow()) {
            kotlinx.coroutines.yield()
        }
        assertIs<UpdateCheckResult.UpToDate>(state.checkResult.value)
        assertNull(state.latestManifest.value)

        served = null
        state.checkNow()
        val d2 = kotlin.time.TimeSource.Monotonic.markNow() + kotlin.time.Duration.parse("5s")
        while (state.checkResult.value is UpdateCheckResult.Checking && !d2.hasPassedNow()) {
            kotlinx.coroutines.yield()
        }
        assertIs<UpdateCheckResult.Failed>(state.checkResult.value)
    }

    // A download that threw (a phone with its download manager off) left the
    // banner at "Downloading 0%", with no way to try again.
    @Test
    fun a_download_that_throws_is_said_and_can_be_tried_again() = runTest {
        val m = UpdateManifest.parse(manifest(450))!!
        var broken = true
        val installer = object : UpdateInstallerHook by NoopUpdateInstallerHook() {
            override suspend fun download(manifest: UpdateManifest, onProgress: (Int) -> Unit, onReady: (String) -> Unit, onFailure: (String) -> Unit) {
                if (broken) throw IllegalArgumentException("Unknown URL content://downloads") else onReady("/tmp/t.apk")
            }
        }
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob())
        val state = UpdateState(scope, StaticUpdateRuntime(versionCode = 440), installer)
        state.onManifest(m)
        state.startDownload(m)
        val end = kotlin.time.TimeSource.Monotonic.markNow() + kotlin.time.Duration.parse("5s")
        while (state.status.value is UpdateStatus.Downloading && !end.hasPassedNow()) kotlinx.coroutines.yield()
        val failed = assertIs<UpdateStatus.Failed>(state.status.value)
        assertTrue("Couldn't download the update" in failed.toString(), "$failed")
        broken = false
        state.startDownload(m)
        val again = kotlin.time.TimeSource.Monotonic.markNow() + kotlin.time.Duration.parse("5s")
        while (state.status.value !is UpdateStatus.Ready && !again.hasPassedNow()) kotlinx.coroutines.yield()
        assertIs<UpdateStatus.Ready>(state.status.value)
    }
}
