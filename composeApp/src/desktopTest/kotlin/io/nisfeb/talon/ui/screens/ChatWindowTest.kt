package io.nisfeb.talon.ui.screens

import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals

class ChatWindowTest {
    // CI, 2026-12-24: a chat opened blank with its message on the device.
    // The rows are read off the main thread, and a window set while that
    // reader was starting was never heard of.
    @Test
    fun `a window set as the rows start reading is never missed`() = runBlocking {
        val missed = (0 until 5_000).count { i ->
            val window = ChatWindow()
            val started = CompletableDeferred<Unit>()
            val read = async(Dispatchers.Default) { started.complete(Unit); window.from.first() }
            started.await()
            repeat(i % 400) { Thread.onSpinWait() }
            window.widenTo(7)
            Snapshot.sendApplyNotifications()
            val got = withTimeoutOrNull(if (i < 100) 300 else 5_000) { read.await() }
            read.cancel()
            // The first is enough to fail on: each costs the whole wait.
            if (got == null) assertEquals(-1, i, "missed on this try")
            got != 7L
        }
        assertEquals(0, missed)
    }

    @Test
    fun `the window only ever widens`() = runBlocking {
        val window = ChatWindow()
        window.widenTo(50)
        window.widenTo(90)
        assertEquals(50, window.from.first())
        window.widenTo(10)
        assertEquals(listOf(10L), window.from.take(1).toList())
    }
}
