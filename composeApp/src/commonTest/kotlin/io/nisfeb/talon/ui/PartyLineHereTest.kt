package io.nisfeb.talon.ui

import io.nisfeb.talon.call.MediaState
import io.nisfeb.talon.call.PartyState
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PartyLineHereTest {
    private val here = "~bus" to "crew"
    private fun live(room: String) =
        PartyState.Live(room = room, members = emptyList(), muted = true, media = MediaState.Live)

    @Test
    fun idleOrFailedAllowsJoining() {
        assertFalse(isOnOrJoiningLine(PartyState.Idle, here, lineKey = null, pendingJoin = null))
        // After leaving, lineKey retains the last granted key while state is Idle: must still allow rejoining.
        assertFalse(isOnOrJoiningLine(PartyState.Idle, here, lineKey = "~bus/crew", pendingJoin = null))
        assertFalse(isOnOrJoiningLine(PartyState.Failed("crew", "dropped"), here, lineKey = "~bus/crew", pendingJoin = null))
        assertFalse(isOnOrJoiningLine(PartyState.Idle, null, lineKey = "~bus/crew", pendingJoin = "~bus/crew"))
    }

    @Test
    fun pendingJoinForThisLineHidesButton() {
        assertTrue(isOnOrJoiningLine(PartyState.Idle, here, lineKey = null, pendingJoin = "~bus/crew"))
        // Pending join for another group or host does not block joining this group's line.
        assertFalse(isOnOrJoiningLine(PartyState.Idle, here, lineKey = null, pendingJoin = "~bus/other"))
        assertFalse(isOnOrJoiningLine(PartyState.Idle, here, lineKey = null, pendingJoin = "~zod/crew"))
        // Already live on another line while switching to this one: hide button while ask is in flight.
        assertTrue(isOnOrJoiningLine(live("other"), here, lineKey = "~bus/other", pendingJoin = "~bus/crew"))
    }

    @Test
    fun connectingOrLiveOnThisLineHidesButton() {
        assertTrue(isOnOrJoiningLine(PartyState.Connecting("crew"), here, lineKey = "~bus/crew", pendingJoin = null))
        assertTrue(isOnOrJoiningLine(live("crew"), here, lineKey = "~bus/crew", pendingJoin = null))
    }

    @Test
    fun connectingOrLiveOnAnotherLineOrHostStillAllowsSwitching() {
        assertFalse(isOnOrJoiningLine(live("other"), here, lineKey = "~bus/other", pendingJoin = null))
        assertFalse(isOnOrJoiningLine(PartyState.Connecting("other"), here, lineKey = "~bus/other", pendingJoin = null))
        // Same room slug on a different host is a different line.
        assertFalse(isOnOrJoiningLine(live("crew"), here, lineKey = "~zod/crew", pendingJoin = null))
        assertFalse(isOnOrJoiningLine(PartyState.Connecting("crew"), here, lineKey = "~zod/crew", pendingJoin = null))
        // Never granted through CallController.
        assertFalse(isOnOrJoiningLine(live("crew"), here, lineKey = null, pendingJoin = null))
    }
}
