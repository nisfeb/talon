package io.nisfeb.talon.ui

import io.nisfeb.talon.data.ContactEntity

/**
 * The people Search offers before anything is typed: those the owner has
 * a chat with, named ones first, then by name without regard to case, at
 * most [max]. [own] is never one of them.
 */
fun searchPeople(contacts: List<ContactEntity>, chatted: Set<String>, max: Int = 6, own: String? = null): List<ContactEntity> =
    contacts
        .filter { it.ship in chatted && it.ship != own }
        .sortedWith(
            compareBy<ContactEntity> { it.nickname.isNullOrBlank() }
                .thenBy { (it.nickname?.takeIf { n -> n.isNotBlank() } ?: it.ship).lowercase() }
                .thenBy { it.ship },
        )
        .take(max)
