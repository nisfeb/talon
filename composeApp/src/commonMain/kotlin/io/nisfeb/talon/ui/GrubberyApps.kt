package io.nisfeb.talon.ui

import io.nisfeb.talon.calendar.CalendarAvailability
import io.nisfeb.talon.mail.MailAvailability

/**
 * What the Apps page says about one Grubbery app.
 *
 * The three apps answer differently — mail knows whether the desk is
 * there but out of date, the calendar only knows its route answered,
 * lattice is a probe — so this maps each vocabulary onto one the page
 * can render, rather than teaching the page three of them.
 */
enum class AppState {
    /** Answering. */
    WORKING,

    /** Not on this ship. Installing is the fix. */
    MISSING,

    /** Fetched on this ship, waiting for the owner to approve its Grubbery permissions. */
    NEEDS_APPROVAL,

    /** Nothing to say about the app: the session is over. */
    SIGNED_OUT,

    /** Not asked yet, or asked and the ship did not answer. */
    UNKNOWN,

    /** Turned off in Talon, so not asked. */
    OFF,
}

/** Which desk an install would fetch, and from whom. */
enum class AppInstall {
    /** Grubbery where it is missing, and the stock desks its shell fetches: lattice, mail, the calendar. */
    GRUBBERY,
    GROUPS,

    /**
     * A desk of the Grubbery shell rather than of kiln: orrery and
     * armillary are published by the same ship but are not part of
     * grubbery, so `|install` never brings them. The shell's own
     * desks/add route does, which is an authenticated call Talon can
     * make, and the owner then approves what the desk reaches on the
     * ship's own page.
     */
    ORRERY,
    ARMILLARY,
}

data class AppRow(
    val name: String,
    val state: AppState,
    /** The sentence under the name. */
    val detail: String,
    /** What installing would fetch, or null where installing is not the fix. */
    val install: AppInstall?,
    /** The ship's own words, when it had any. */
    val error: String? = null,
) {
    val canInstall: Boolean get() = install != null
}

/**
 * Whether [pendingPermits] (from `/apps/grubbery/asks.json`) names [appKey].
 * Entries are paths like `/apps/auspex` or `/apps/calendar.calendar`; match on
 * the app segment so an installed app waiting for permissions approval isn't
 * mislabelled "not installed".
 */
internal fun isAppPendingApproval(appKey: String, pendingPermits: List<String>?): Boolean {
    if (pendingPermits.isNullOrEmpty()) return false
    val target = appKey.lowercase()
    return pendingPermits.any { raw ->
        raw.trim()
            .removePrefix("/apps/")
            .substringBefore('/')
            .substringBefore('.')
            .lowercase() == target
    }
}

/**
 * Clean up an app row's error line so Settings → Apps never displays bare
 * `"no reason given"` (from an empty HTTP 404/500 body) or repeats the row's
 * own signed-out sentence.
 */
internal fun sanitizeAppError(state: AppState, error: String?): String? {
    val trimmed = error?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val isNoReason = trimmed.equals("no reason given", ignoreCase = true)
    return when (state) {
        AppState.MISSING, AppState.NEEDS_APPROVAL -> if (isNoReason) null else trimmed
        AppState.SIGNED_OUT -> if (isNoReason || trimmed.equals("Signed out of your Groundwire node.", ignoreCase = true)) null else trimmed
        AppState.UNKNOWN, AppState.WORKING, AppState.OFF ->
            if (isNoReason) "Your Groundwire node returned an error without details." else trimmed
    }
}

private fun unknownDetail(error: String?, checking: Boolean): String = when {
    checking -> "Checking your Groundwire node…"
    error != null -> "Could not check this app on your Groundwire node."
    else -> "Not asked yet."
}

private fun needsApprovalRow(name: String, error: String?): AppRow =
    AppRow(
        name = name,
        state = AppState.NEEDS_APPROVAL,
        detail = "Installed on your Groundwire node, waiting for permissions approval.",
        install = null,
        error = sanitizeAppError(AppState.NEEDS_APPROVAL, error),
    )

/** Mail is a stock desk of the Grubbery shell, so it can be missing two ways; one install fixes both. */
fun mailRow(
    availability: MailAvailability,
    error: String?,
    pendingApproval: Boolean = false,
    checking: Boolean = false,
): AppRow = when (availability) {
    MailAvailability.PRESENT ->
        AppRow("Mail", AppState.WORKING, "Answering on this node.", null, sanitizeAppError(AppState.WORKING, error))
    MailAvailability.NO_GRUBBERY ->
        if (pendingApproval) needsApprovalRow("Mail", error)
        else AppRow("Mail", AppState.MISSING, "Mail runs in Grubbery, which this node does not have. Groundwire can add both.", AppInstall.GRUBBERY, sanitizeAppError(AppState.MISSING, error))
    MailAvailability.NOT_FETCHED ->
        if (pendingApproval) needsApprovalRow("Mail", error)
        else AppRow("Mail", AppState.MISSING, "Grubbery is here, but not its Mail yet. Groundwire can fetch it.", AppInstall.GRUBBERY, sanitizeAppError(AppState.MISSING, error))
    MailAvailability.SIGNED_OUT ->
        AppRow("Mail", AppState.SIGNED_OUT, "Signed out of your Groundwire node.", null, sanitizeAppError(AppState.SIGNED_OUT, error))
    MailAvailability.UNKNOWN -> {
        val clean = sanitizeAppError(AppState.UNKNOWN, error)
        AppRow("Mail", AppState.UNKNOWN, unknownDetail(clean, checking), null, clean)
    }
}

/**
 * The calendar is a stock desk of the Grubbery shell. One that does not
 * answer is missing, whether the shell is or only the desk, and the
 * install does what either needs, so there is nothing to tell apart.
 */
fun calendarRow(
    availability: CalendarAvailability,
    error: String?,
    pendingApproval: Boolean = false,
    checking: Boolean = false,
): AppRow = when (availability) {
    CalendarAvailability.PRESENT ->
        AppRow("Calendar", AppState.WORKING, "Answering on this node.", null, sanitizeAppError(AppState.WORKING, error))
    CalendarAvailability.SIGNED_OUT ->
        AppRow("Calendar", AppState.SIGNED_OUT, "Signed out of your Groundwire node.", null, sanitizeAppError(AppState.SIGNED_OUT, error))
    CalendarAvailability.UNKNOWN -> {
        val clean = sanitizeAppError(AppState.UNKNOWN, error)
        AppRow("Calendar", AppState.UNKNOWN, unknownDetail(clean, checking), null, clean)
    }
    CalendarAvailability.ABSENT ->
        if (pendingApproval) needsApprovalRow("Calendar", error)
        else AppRow("Calendar", AppState.MISSING, "Not on this node yet. Groundwire can fetch it with Grubbery.", AppInstall.GRUBBERY, sanitizeAppError(AppState.MISSING, error))
}

/**
 * Lattice is a stock desk of the Grubbery shell, probed rather than
 * subscribed: null is "not asked yet", which is not the same as absent.
 */
fun latticeRow(
    installed: Boolean?,
    error: String? = null,
    pendingApproval: Boolean = false,
    checking: Boolean = false,
): AppRow = when (installed) {
    true -> AppRow("Lattice", AppState.WORKING, "Answering on this node.", null, sanitizeAppError(AppState.WORKING, error))
    false ->
        if (pendingApproval) needsApprovalRow("Lattice", error)
        else AppRow("Lattice", AppState.MISSING, "Not on this node yet. Groundwire can fetch it with Grubbery.", AppInstall.GRUBBERY, sanitizeAppError(AppState.MISSING, error))
    null -> {
        val clean = sanitizeAppError(AppState.UNKNOWN, error)
        AppRow("Lattice", AppState.UNKNOWN, unknownDetail(clean, checking), null, clean)
    }
}

/**
 * Groups is its own desk, from its own publisher, and it is what chat
 * itself runs on: without it there are no groups, channels or DMs.
 */
fun groupsRow(
    installed: Boolean?,
    error: String? = null,
    checking: Boolean = false,
): AppRow = when (installed) {
    true -> AppRow("Groups", AppState.WORKING, "Answering on this node.", null, sanitizeAppError(AppState.WORKING, error))
    false -> AppRow("Groups", AppState.MISSING, "Chat runs on Groups, which this node does not have.", AppInstall.GROUPS, sanitizeAppError(AppState.MISSING, error))
    null -> {
        val clean = sanitizeAppError(AppState.UNKNOWN, error)
        AppRow("Groups", AppState.UNKNOWN, unknownDetail(clean, checking), null, clean)
    }
}

/**
 * Orrery is its own desk app from the same publisher, added to the
 * ship's Grubbery shell rather than installed by kiln. That is an
 * authenticated call, so the row offers it, and the shell then syncs
 * the desk and asks the owner to approve what it reaches.
 */
fun orreryRow(
    availability: io.nisfeb.talon.orrery.OrreryAvailability,
    error: String? = null,
    pendingApproval: Boolean = false,
    checking: Boolean = false,
): AppRow = when (availability) {
    io.nisfeb.talon.orrery.OrreryAvailability.PRESENT ->
        AppRow("Orrery", AppState.WORKING, "Answering on this node.", null, sanitizeAppError(AppState.WORKING, error))
    io.nisfeb.talon.orrery.OrreryAvailability.MISSING ->
        if (pendingApproval) needsApprovalRow("Orrery", error)
        else AppRow("Orrery", AppState.MISSING, "Not on this node. Groundwire can add it to your Grubbery shell.", AppInstall.ORRERY, sanitizeAppError(AppState.MISSING, error))
    io.nisfeb.talon.orrery.OrreryAvailability.SIGNED_OUT ->
        AppRow("Orrery", AppState.SIGNED_OUT, "Signed out of your Groundwire node.", null, sanitizeAppError(AppState.SIGNED_OUT, error))
    io.nisfeb.talon.orrery.OrreryAvailability.UNKNOWN -> {
        val clean = sanitizeAppError(AppState.UNKNOWN, error)
        AppRow("Orrery", AppState.UNKNOWN, unknownDetail(clean, checking), null, clean)
    }
}

/** Orrery while the assistant's switch is off: nothing has asked the ship, so say where it is turned on. */
fun orreryOffRow(): AppRow =
    AppRow("Orrery", AppState.OFF, "Turn on Groundwire Assistant in Settings, under Assistant, to use it.", null)

/**
 * Armillary is its own desk app from the same publisher, added to the
 * shell the same way orrery is.
 */
fun armillaryRow(
    availability: io.nisfeb.talon.armillary.ArmillaryAvailability,
    error: String? = null,
    pendingApproval: Boolean = false,
    checking: Boolean = false,
): AppRow = when (availability) {
    io.nisfeb.talon.armillary.ArmillaryAvailability.PRESENT ->
        AppRow("Armillary", AppState.WORKING, "Answering on this node.", null, sanitizeAppError(AppState.WORKING, error))
    io.nisfeb.talon.armillary.ArmillaryAvailability.MISSING ->
        if (pendingApproval) needsApprovalRow("Armillary", error)
        else AppRow("Armillary", AppState.MISSING, "Not on this node. Groundwire can add it to your Grubbery shell.", AppInstall.ARMILLARY, sanitizeAppError(AppState.MISSING, error))
    io.nisfeb.talon.armillary.ArmillaryAvailability.SIGNED_OUT ->
        AppRow("Armillary", AppState.SIGNED_OUT, "Signed out of your Groundwire node.", null, sanitizeAppError(AppState.SIGNED_OUT, error))
    io.nisfeb.talon.armillary.ArmillaryAvailability.UNKNOWN -> {
        val clean = sanitizeAppError(AppState.UNKNOWN, error)
        AppRow("Armillary", AppState.UNKNOWN, unknownDetail(clean, checking), null, clean)
    }
}

/**
 * Where a ship's Grubbery keeps the permissions its apps ask for.
 * Under /apps like any installed app's own pages, not under /grubbery,
 * which is the framework's internal nexuses.
 */
fun permitsUrl(shipUrl: String): String = shipUrl.trimEnd('/') + "/apps/grubbery/permits"
