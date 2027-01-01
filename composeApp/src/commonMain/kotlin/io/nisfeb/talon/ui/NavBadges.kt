package io.nisfeb.talon.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import io.nisfeb.talon.calendar.Shares
import io.nisfeb.talon.data.AppDatabase
import io.nisfeb.talon.data.latestPerConversation
import io.nisfeb.talon.orrery.OrreryAction
import io.nisfeb.talon.ui.screens.isOrphanedChannel
import io.nisfeb.talon.urbit.TlonChatRepo
import io.nisfeb.talon.util.nowMs
import io.nisfeb.talon.util.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

/**
 * What waits in every section, for both shells' menus. Each shell used to
 * collect its own, and Android's had no dot for statuses, invites or
 * offered calendars.
 */
@Composable
fun rememberMenuBadges(
    db: AppDatabase,
    repo: TlonChatRepo,
    ship: String?,
    menuSeen: MenuSeenStore,
    mail: StateFlow<NavBadge?>,
    shares: StateFlow<Shares?>,
    assistantNews: StateFlow<Boolean>,
    actions: List<OrreryAction>,
): MenuBadges {
    val chats by remember(db, repo) { chatsUnread(db, repo) }.collectAsState(initial = 0)
    val threads by remember(db) { db.followedThreads().streamAnyUnread() }.collectAsState(initial = false)
    val notices by remember(db) { db.notices().unreadCount() }.collectAsState(initial = 0)
    val statuses by remember(db) { db.contacts().streamStatusFeed() }.collectAsState(initial = emptyList())
    val seen by menuSeen.state.collectAsState()
    // The marker travels: statuses read on another device are read here too.
    val syncedSeenMs by remember(repo) { repo.settingsSync?.statusesSeenMs ?: MutableStateFlow(0L) }.collectAsState()
    val invites by repo.invitesFlow.collectAsState()
    val mailBadge by mail.collectAsState()
    val offered by shares.collectAsState()
    val news by assistantNews.collectAsState()
    return remember(chats, threads, notices, statuses, seen, syncedSeenMs, invites, mailBadge, offered, news, actions, ship) {
        val pending = invites.orEmpty()
        MenuBadges(
            chats = chats,
            mail = mailBadge,
            // Until they are looked at, as the dot always was.
            invites = if (invitesSnapshot(pending.map { it.flag }) != seen.lastSeenInvitesSnapshot) pending.size else 0,
            calendarOffers = offered?.offers.orEmpty().size,
            // A proposal is a question, and a question nobody sees is the
            // same as no question.
            actions = actions.count { it.status == "proposed" },
            notices = notices,
            statusesFresh = statuses.any { c ->
                (c.statusUpdatedMs ?: 0L) > maxOf(seen.lastSeenStatusesMs, syncedSeenMs) &&
                    !c.status.isNullOrBlank() && c.ship != ship
            },
            assistantNews = news,
            threadsUnread = threads,
        )
    }
}

/** The unread messages of the chats the list shows, its Groups and DMs tabs together: none of a group since left. */
internal fun chatsUnread(db: AppDatabase, repo: TlonChatRepo): Flow<Int> = combine(
    db.latestPerConversation(), db.unreads().stream(), db.contactMap(), repo.groupsKnown,
) { latest, unreads, contacts, groupsKnown ->
    val listed = latest.mapTo(HashSet()) { it.whom }
    unreads.filter { it.whom in listed && !isOrphanedChannel(it.whom, contacts, groupsKnown) }.sumOf { it.count }
}.distinctUntilChanged().flowOn(Dispatchers.Default)

/** [item] was opened: what its badge said is new has been looked at. */
fun markSectionSeen(item: RailItem, menuSeen: MenuSeenStore, repo: TlonChatRepo) {
    when (item) {
        RailItem.Statuses -> {
            val now = nowMs()
            menuSeen.markStatusesSeenAt(now)
            repo.pushScope.launch { runSuspendCatching { repo.settingsSync?.pushStatusesSeen(now) } }
        }
        RailItem.Invites -> menuSeen.markInvitesSeen(invitesSnapshot(repo.invitesFlow.value.orEmpty().map { it.flag }))
        else -> Unit
    }
}
