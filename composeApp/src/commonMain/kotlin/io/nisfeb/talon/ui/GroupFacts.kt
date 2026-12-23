package io.nisfeb.talon.ui

/**
 * The one line under a group's name: what it is about, then how many are in
 * it. [members] is null for a group the ship has not answered for: nothing
 * is said, which is not "0 members". Null when there is nothing to say.
 */
internal fun groupFacts(description: String?, members: Int?): String? {
    val about = description?.trim()?.takeIf { it.isNotEmpty() }
    val count = members?.let { if (it == 1) "1 member" else "$it members" }
    return listOfNotNull(about, count).takeIf { it.isNotEmpty() }?.joinToString(" · ")
}
