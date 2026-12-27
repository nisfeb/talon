package io.nisfeb.talon.call

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate

/**
 * A controller for a call answered before the app has one of its own: a
 * push started the process, and the screens that build it may not run
 * until the phone is unlocked. The app takes this same one over when it
 * comes, since a second would drop the call or ring it twice.
 */
object CallBeforeApp {
    private class Early(val ship: String, val controller: CallController)

    private val early = MutableStateFlow<Early?>(null)

    /** Start the controller [make] gives for [ship], unless one is running already. */
    fun begin(ship: String, make: () -> CallController): CallController? {
        if (CallController.anyStarted()) return null
        val c = make()
        early.value = Early(ship, c)
        c.start()
        return c
    }

    /** The running controller for [ship], the caller's to stop from now on. */
    fun adopt(ship: String): CallController? =
        early.getAndUpdate { if (it?.ship == ship) null else it }?.takeIf { it.ship == ship }?.controller

    /** Stop [c] once its call is over, unless the app took it. True when stopped here. */
    suspend fun finish(c: CallController): Boolean {
        c.state.first { it is CallUiState.None }
        if (early.getAndUpdate { if (it?.controller === c) null else it }?.controller !== c) return false
        c.stop()
        return true
    }
}
