package io.nisfeb.talon.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import io.nisfeb.talon.data.AppDatabase
import androidx.compose.runtime.Immutable
import io.nisfeb.talon.data.ChannelGroupEntity
import io.nisfeb.talon.data.ClubEntity
import io.nisfeb.talon.data.ContactEntity
import io.nisfeb.talon.data.GroupEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlin.concurrent.Volatile
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.first

/**
 * Synchronous directory built from snapshots of the contacts, clubs,
 * groups, and channel_groups tables. Screens collect the combined flow
 * once and pass the resulting map into rows so each row is an O(1)
 * lookup rather than a DB round-trip.
 */
@Immutable
data class ContactMap(
    val contacts: List<ContactEntity> = emptyList(),
    val clubs: List<ClubEntity> = emptyList(),
    val groups: List<GroupEntity> = emptyList(),
    val channelGroups: List<ChannelGroupEntity> = emptyList(),
    /** Ignore nicknames and mnemonyms; show the raw @p everywhere. */
    val alwaysPatp: Boolean = false,
    /** Bumped as looked-up names arrive or the setting for them flips,
     *  so a map built before is not equal to one built after. */
    val namesGeneration: Int = 0,
    /** Bot ship to whether its gateway is up ([io.nisfeb.talon.urbit.BotLiveness]); absent is unknown. */
    val botOnline: Map<String, Boolean> = emptyMap(),
) {
    /** A message's byline: the name, "Bot · Offline" for a bot that is, and the time. */
    fun byline(ship: String, name: String, stamp: String): String =
        if (botOnline[ship] == false) "$name · Bot · Offline · $stamp" else "$name · $stamp"

    private val byShip: Map<String, ContactEntity> =
        contacts.associateBy(ContactEntity::ship)
    private val byClub: Map<String, ClubEntity> = clubs.associateBy(ClubEntity::id)
    private val byGroupFlag: Map<String, GroupEntity> =
        groups.associateBy(GroupEntity::flag)
    private val nestToFlag: Map<String, String> =
        channelGroups.associate { it.nest to it.groupFlag }
    private val flagToNests: Map<String, List<String>> =
        channelGroups.groupBy(ChannelGroupEntity::groupFlag) { it.nest }
    private val nestToTitle: Map<String, String> =
        channelGroups.mapNotNull { ch ->
            ch.title?.takeIf { it.isNotBlank() }?.let { ch.nest to it }
        }.toMap()

    /**
     * Changes exactly when [displayName] would start giving different
     * answers, so caches that store rendered names can key on it. Only
     * nicknames and the two naming flags matter — an avatar or colour
     * change rebuilds the ContactMap but must not invalidate rendered
     * message text.
     */
    val namesVersion: Int by lazy {
        var h = if (alwaysPatp) 1 else 0
        h = h * 31 + namesGeneration
        for (c in contacts) {
            h = h * 31 + c.ship.hashCode()
            h = h * 31 + (c.nickname?.hashCode() ?: 0)
        }
        h
    }

    fun nickname(ship: String): String? = byShip[ship]?.nickname

    /** The ship behind a name we showed somewhere outside the app —
     *  a Recents entry hands back whatever it was given. */
    fun shipForDisplayName(name: String): String? {
        if (name.startsWith("~")) return name
        val n = name.trim()
        return byShip.keys.firstOrNull { displayName(it).equals(n, ignoreCase = true) }
    }
    fun avatar(ship: String): String? = byShip[ship]?.avatarUrl
    fun displayName(ship: String): String =
        if (alwaysPatp) {
            // A comet keeps its word name: its @p is its key, fifty-six
            // characters nobody reads, and the setting is about telling
            // ships by their own names rather than anyone's nicknames.
            Mnemonym.display(ship) ?: ship
        } else {
            nickname(ship) ?: handle(ship)
        }
    /**
     * What a ship is called with nicknames set aside.
     *
     * Its word name if it has one, otherwise its @p. This is the line
     * that goes under a nickname, and for a comet it is the only thing
     * ever shown: a comet's @p is the fifty-six characters its name
     * exists to replace, so no surface puts one in front of anybody.
     */
    fun handle(ship: String): String = shipHandle(ship)

    fun contact(ship: String): ContactEntity? = byShip[ship]
    fun shipColor(ship: String): String? = byShip[ship]?.color

    fun conversationColor(whom: String): String? = when {
        whom.startsWith("~") -> byShip[whom]?.color
        whom.startsWith("chat/") || whom.startsWith("heap/") || whom.startsWith("diary/") -> {
            val img = nestToFlag[whom]?.let { byGroupFlag[it]?.image }
            if (img != null && img.startsWith("#")) img else null
        }
        else -> null
    }

    fun conversationLabel(whom: String): String = when {
        whom.startsWith("~") -> displayName(whom)
        whom.startsWith("0v") -> byClub[whom]?.title?.takeIf { it.isNotBlank() } ?: whom
        whom.startsWith("chat/") ||
            whom.startsWith("diary/") ||
            whom.startsWith("heap/") -> {
            val channelTitle = nestToTitle[whom]
            val channel = channelTitle ?: ("#" + whom.substringAfterLast('/'))
            val groupTitle = nestToFlag[whom]?.let { byGroupFlag[it]?.title }
            if (!groupTitle.isNullOrBlank()) "$groupTitle · $channel" else channel
        }
        else -> whom
    }

    /** The name an avatar draws its initials and colour from: a channel's is its group's, as on the group's own card. */
    fun avatarLabel(whom: String): String =
        nestToFlag[whom]?.let { byGroupFlag[it]?.title }?.takeIf { it.isNotBlank() } ?: conversationLabel(whom)

    fun conversationAvatar(whom: String): String? = when {
        whom.startsWith("~") -> byShip[whom]?.avatarUrl
        whom.startsWith("chat/") ||
            whom.startsWith("diary/") ||
            whom.startsWith("heap/") -> nestToFlag[whom]?.let { byGroupFlag[it]?.image }
        else -> null
    }

    fun allGroups(): List<GroupEntity> =
        byGroupFlag.values.sortedBy { (it.title ?: it.flag).lowercase() }

    fun group(flag: String): GroupEntity? = byGroupFlag[flag]

    fun groupOfChannel(whom: String): String? = nestToFlag[whom]

    fun channelsOfGroup(flag: String): List<String> = flagToNests[flag].orEmpty()

    fun channelShortName(whom: String): String =
        nestToTitle[whom] ?: ("#" + whom.substringAfterLast('/'))

    companion object {
        val EMPTY = ContactMap()
    }
}

/**
 * What a ship is called with nobody's nicknames involved: its word
 * name if it has one, otherwise its @p.
 *
 * The same rule as [ContactMap.handle] and the same one definition,
 * but reachable without a ContactMap -- the ship switcher lists the
 * accounts you are signed in to, where there is no such thing as
 * somebody else's name for them, and it was printing a comet's full
 * @p because it had no contact data to consult.
 */
fun shipHandle(ship: String, nonCometNames: Boolean = AzimuthNames.enabled.value): String =
    // A comet spells its own fingerprint, so it needs nothing fetched
    // and nobody's permission.
    Mnemonym.display(ship)
        ?: (if (nonCometNames) AzimuthNames.nameFor(ship) else null)
        ?: ship

/** What a party line calls [ship] for those with no name of their own for it: its nickname, a comet's mnemonym, else the @p. */
fun partyName(contacts: ContactMap, ship: String): String =
    contacts.nickname(ship)?.takeIf { it.isNotBlank() } ?: Mnemonym.forShip(ship) ?: ship

/**
 * The unabridged word name, for telling apart two ships whose short
 * names came out the same.
 */
fun shipHandleLong(ship: String): String? =
    Mnemonym.forShip(ship) ?: AzimuthNames.fullNameFor(ship)

/**
 * A handle for each of [ships], lengthened only where it has to be.
 *
 * Two comets can abridge to the same two words. Shown side by side --
 * in a picker, or as two of your own accounts -- the same name twice
 * tells nobody apart, so those rows get the unabridged name instead.
 */
fun shipHandles(ships: Collection<String>): Map<String, String> {
    val short = ships.associateWith { shipHandle(it) }
    val clashing = short.values.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
    return short.mapValues { (ship, name) ->
        if (name in clashing) shipHandleLong(ship) ?: name else name
    }
}

/**
 * The last [ContactMap] anybody built, so a screen opening can start
 * from the names it had a moment ago rather than from none at all.
 *
 * Built empty, a screen shows every ship as its bare @p and every
 * avatar as a fallback for the frame it takes Room to answer, and
 * then the whole thing lands at once -- which reads as the page
 * assembling itself even when its actual content was never missing.
 * Sixteen screens did that; this is the one place they all now start
 * from.
 *
 * It is the signed-in ship's, and [forget] is called when that
 * changes, because another ship's nicknames are worse than none.
 */
object LastContactMap {
    @Volatile
    var value: ContactMap = ContactMap.EMPTY
        private set

    internal fun remember(map: ContactMap) { value = map }

    /** On the way out of a ship, and on the way in to another. */
    fun forget() { value = ContactMap.EMPTY }
}

/**
 * Combine every directory DAO flow into one ContactMap flow.
 *
 * Status updates land via %contacts /v1/news roughly every minute on
 * an active network. They change `status` + `statusUpdatedMs` but
 * none of the fields ContactMap actually uses (ship, nickname,
 * avatarUrl, color). The default `distinctUntilChanged()` would still
 * pass those re-emissions through because the entity equals differs,
 * which then rebuilds ContactMap and recomposes every consumer
 * (DmListScreen, every chat row's avatar/label, etc.) for nothing.
 *
 * The custom equivalence below treats two contact lists as equal
 * when their *display* projection matches — status / bio / mod-at
 * differences pass silently. Consumers that need fresh status (only
 * ContactProfileSheet today) read directly from
 * [io.nisfeb.talon.data.ContactDao.streamOne].
 */
fun contactMapFlow(
    contactsFlow: Flow<List<ContactEntity>>,
    clubsFlow: Flow<List<ClubEntity>>,
    groupsFlow: Flow<List<GroupEntity>>,
    channelGroupsFlow: Flow<List<ChannelGroupEntity>>,
    // Defaulted to the app-wide switch so the ~17 call sites don't
    // each have to thread a UiSettings reference through; flipping
    // it re-emits every ContactMap and re-renders names.
    alwaysPatpFlow: Flow<Boolean> = ShipNames.alwaysPatp,
    /** Ticks as looked-up names arrive, so a row drawn before the
     *  answer landed is redrawn once it has. */
    namesGenerationFlow: Flow<Int> = AzimuthNames.generation,
    botOnlineFlow: Flow<Map<String, Boolean>> = io.nisfeb.talon.urbit.BotLiveness.online,
): Flow<ContactMap> = combine(
    contactsFlow.distinctUntilChanged(::sameContactDisplay),
    clubsFlow.distinctUntilChanged(),
    groupsFlow.distinctUntilChanged(),
    channelGroupsFlow.distinctUntilChanged(),
    // Three inputs ride one slot: `combine` only types five.
    combine(
        alwaysPatpFlow.distinctUntilChanged(),
        namesGenerationFlow.distinctUntilChanged(),
        botOnlineFlow.distinctUntilChanged(),
    ) { patp, gen, bots -> Triple(patp, gen, bots) },
) { c, cl, g, cg, (patp, gen, bots) -> ContactMap(c, cl, g, cg, patp, gen, bots) }
    .onEach {
        LastContactMap.remember(it)
        // Story parsing runs outside composition (StoryCache, ingest),
        // so the naming policy is published from here.
        ShipNames.setResolver(it.namesVersion, it::displayName)
    }
    .flowOn(Dispatchers.Default)
    // Conflate so cascading bootstrap emissions (e.g. all four DAOs
    // streaming initial values within a frame of each other) collapse
    // into one ContactMap rebuild instead of four. Building 5 maps
    // via associateBy/groupBy on every input tick was the single
    // biggest non-Main-thread allocation cost during login.
    .conflate()

// `internal` so the test source set can drive the predicate without
// bringing up a full Room DAO. Behaviour pinned in
// commonTest/.../ContactsTest.kt.
internal fun sameContactDisplay(a: List<ContactEntity>, b: List<ContactEntity>): Boolean {
    if (a === b) return true
    if (a.size != b.size) return false
    for (i in a.indices) {
        val x = a[i]
        val y = b[i]
        if (x.ship != y.ship ||
            x.nickname != y.nickname ||
            x.avatarUrl != y.avatarUrl ||
            x.color != y.color
        ) {
            return false
        }
    }
    return true
}

private val sharedContactMaps = io.nisfeb.talon.util.OneSlot<AppDatabase, StateFlow<ContactMap>> { db ->
    contactMapFlow(
        db.contacts().stream(),
        db.clubs().stream(),
        db.groups().streamGroups(),
        db.groups().streamChannelGroups(),
    ).stateIn(io.nisfeb.talon.data.sharingFor(db), SharingStarted.WhileSubscribed(5_000), LastContactMap.value)
}

/**
 * The contact map, built once per database and shared, starting from the
 * last one anybody had rather than from none. Each of the ~19 screens
 * holding one ran its four queries and built its maps on every write.
 */
fun AppDatabase.contactMap(): StateFlow<ContactMap> = sharedContactMaps.of(this)

/** The contact map as the database has it now, for code no screen is running (a push woke the app). */
suspend fun AppDatabase.contactMapNow(): ContactMap =
    contactMapFlow(contacts().stream(), clubs().stream(), groups().streamGroups(), groups().streamChannelGroups()).first()

/** [contactMap], as a screen holds it: not collected while the app is out of sight. */
@Composable
fun rememberContactMap(db: AppDatabase): State<ContactMap> =
    db.contactMap().collectAsStateWithLifecycle()
