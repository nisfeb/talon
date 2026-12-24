package io.nisfeb.talon.urbit

/**
 * Portable data types for group administration.
 *
 * In app/, these are nested inside TlonChatRepo (which depends on Room).
 * For commonMain, they live here as top-level classes so GroupAdminParser
 * can reference them without pulling in the Room/Android dependency chain.
 *
 * In Stage D, TlonChatRepo will be decomposed and these types will be
 * the canonical definitions.
 */
data class AdminGroup(
    val flag: String,
    val title: String?,
    val description: String?,
    val image: String?,
    val cover: String?,
    val members: List<AdminMember>,
    /** False when the record had neither seats nor a fleet: [members] is empty because nothing was said, not because nobody is in. */
    val membersListed: Boolean = true,
    val cordonKind: String,
    val privacy: String?,
    val bannedShips: Set<String>,
    val invitedTokenByShip: Map<String, String>,
    val directInvitedShips: Set<String>,
    val pendingShips: Set<String>,
    val adminSects: Set<String>,
    /** The group's channels, as its own record has them. */
    val channels: List<AdminChannel> = emptyList(),
    /** The group's roles: id to title. */
    val roles: Map<String, String> = emptyMap(),
)

/** The groups with requests waiting first, the most first, then the rest by title ignoring case. */
fun waitingFirst(groups: List<AdminGroup>): List<AdminGroup> =
    groups.sortedWith(compareByDescending<AdminGroup> { it.pendingShips.size }.thenBy { (it.title ?: it.flag).lowercase() })

/** What a group waits on, for its row on Moderation. Reports are not read (see the plan's rulings). */
fun moderationLine(group: AdminGroup): String = when (val n = group.pendingShips.size) {
    0 -> "Nothing waiting"
    1 -> "1 request"
    else -> "$n requests"
}

/**
 * One channel as the group's record has it. [readers] are role ids, and
 * none means every member reads it. [editable] is false where the record
 * lacked a field a whole-channel edit must send back, which would
 * otherwise be sent back as something the owner never set.
 */
data class AdminChannel(
    val nest: String,
    val title: String,
    val description: String,
    val image: String,
    val cover: String,
    val addedMs: Long,
    val section: String,
    val readers: Set<String>,
    val join: Boolean,
    val editable: Boolean,
) {
    /** chat, heap or diary: what kind of channel it is. */
    val kind: String get() = nest.substringBefore('/')
}

data class AdminMember(
    val ship: String,
    val sects: Set<String>,
    val isAdmin: Boolean,
)

/**
 * Decide whether [ourPatp] is allowed to pin posts in the channel
 * whose enclosing [groupFlag] is given. The group host is always
 * implicit admin (Tlon convention — the flag's leading patp is the
 * group host); for anyone else we look them up in [adminGroups],
 * which `TlonChatRepo.refreshAdminGroups()` populates with the
 * groups the user is an admin in.
 *
 * Returns false when [groupFlag] is null (channel not yet linked to
 * a group locally — happens briefly during bootstrap; better to hide
 * the affordance than to mislead).
 *
 * The implicit-host shortcut keeps the gate working before
 * [adminGroups] is populated — without it, a user would have to wait
 * for the bootstrap admin scry to complete (10-30s on a busy ship)
 * before seeing the pin option on their own host group.
 */
fun canPinInGroup(
    ourPatp: String,
    groupFlag: String?,
    adminGroups: List<AdminGroup>?,
): Boolean {
    if (groupFlag == null) return false
    val host = groupFlag.substringBefore('/')
    if (host == ourPatp) return true
    val list = adminGroups ?: return false
    return list.any { it.flag == groupFlag }
}
