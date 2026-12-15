package io.nisfeb.talon.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import io.nisfeb.talon.call.CallController
import io.nisfeb.talon.call.PartyLine
import io.nisfeb.talon.call.PartyLineHost
import io.nisfeb.talon.call.PartyState
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.urbit.TlonChatRepo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * The party line of the group a chat is in, as its header offers it, or
 * on a phone its Info: [groupRoom] the group's room whether or not a
 * line is open there, [room] the same once the line is known to exist,
 * [present] how many are on it, and [join] the way on (start it, where
 * we host the group, else join). [join] is null with no line here, no
 * call engine, or when we are already on (or joining) this line.
 */
data class PartyLineHere(
    val groupRoom: Pair<String, String>?,
    val room: Pair<String, String>?,
    val present: Int,
    val join: (() -> Unit)?,
)

/**
 * Whether we are already on, connecting to, or asking to join [here]
 * (`host` to `room`). Hides the redundant join-party-line button once
 * the user is already in or joining this chat's line, while keeping it
 * available to switch from another group's line or retry after failure.
 */
fun isOnOrJoiningLine(
    state: PartyState,
    here: Pair<String, String>?,
    lineKey: String?,
    pendingJoin: String?,
): Boolean {
    if (here == null) return false
    val key = "${here.first}/${here.second}"
    if (pendingJoin == key) return true
    val stateRoom = when (state) {
        is PartyState.Connecting -> state.room
        is PartyState.Live -> state.room
        else -> null
    } ?: return false
    return stateRoom == here.second && lineKey == key
}

/**
 * [PartyLineHere] for [whom], shared by both app roots and by the chat
 * and its Info, so they agree, as [rememberPartyRecording] is. Asks the
 * host once per group whether a line exists when we hold no invite:
 * a member whose ship had no %trunk when the host announced never heard
 * about it ([CallController.lookForLine] asks only once). Occupancy is
 * the chat's to ask for; this reads what has come.
 */
@Composable
fun rememberPartyLineHere(
    whom: String?,
    callController: CallController?,
    partyLine: PartyLine?,
    db: AppDatabase,
    repo: TlonChatRepo,
    ourShip: String?,
    /** The room's title for everyone on it: the conversation's label, not its key. */
    title: (whom: String) -> String,
    /** The app's own scope: a join outlives the screen it was asked from. */
    scope: CoroutineScope,
): PartyLineHere {
    val hostedRooms by remember(callController) {
        callController?.rooms ?: MutableStateFlow(emptyMap())
    }.collectAsState()
    val knownInvites by remember(callController) {
        callController?.invites ?: MutableStateFlow(emptyMap())
    }.collectAsState()
    val groupRoom by produceState<Pair<String, String>?>(null, whom) {
        value = whom?.let { PartyLineHost.roomFor(db, it) }
    }
    LaunchedEffect(groupRoom) {
        val (h, n) = groupRoom ?: return@LaunchedEffect
        callController?.lookForLine(h, n)
    }
    val room = groupRoom?.takeIf { (h, n) -> hostedRooms.containsKey("$h/$n") || knownInvites.containsKey("$h/$n") }
    val presence by remember(callController) {
        callController?.presence ?: MutableStateFlow(emptyMap())
    }.collectAsState()
    val partyState by remember(partyLine) {
        partyLine?.state ?: MutableStateFlow(PartyState.Idle)
    }.collectAsState()
    val pendingJoin by remember(callController) {
        callController?.pendingJoin ?: MutableStateFlow(null)
    }.collectAsState()
    val activeLineKey by remember(callController) {
        callController?.lineKeyFlow ?: MutableStateFlow(null)
    }.collectAsState()
    // While we are on this line the roster we can see is the floor: a
    // member on a build that does not heartbeat is still there.
    val live = (partyState as? PartyState.Live)
        ?.takeIf { onThisLine(it, room, activeLineKey) }
        ?.members?.size ?: 0
    val present = maxOf(room?.let { (h, n) -> presence["$h/$n"] } ?: 0, live)
    val alreadyOn = isOnOrJoiningLine(partyState, room, activeLineKey, pendingJoin)
    val join: (() -> Unit)? = if (
        callController != null &&
        partyLine != null &&
        room != null &&
        whom != null &&
        !alreadyOn
    ) {
        {
            if (room.first == ourShip) {
                scope.launch { PartyLineHost.startLine(callController, repo, db, whom, title(whom)) }
            } else {
                scope.launch { PartyLineHost.joinLine(callController, db, whom) }
            }
        }
    } else {
        null
    }
    return PartyLineHere(groupRoom, room, present, join)
}
