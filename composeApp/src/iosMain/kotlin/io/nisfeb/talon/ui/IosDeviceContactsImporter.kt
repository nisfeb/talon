package io.nisfeb.talon.ui

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Contacts.CNAuthorizationStatusAuthorized
import platform.Contacts.CNAuthorizationStatusDenied
import platform.Contacts.CNAuthorizationStatusLimited
import platform.Contacts.CNAuthorizationStatusNotDetermined
import platform.Contacts.CNAuthorizationStatusRestricted
import platform.Contacts.CNContact
import platform.Contacts.CNContactEmailAddressesKey
import platform.Contacts.CNContactFamilyNameKey
import platform.Contacts.CNContactFetchRequest
import platform.Contacts.CNContactGivenNameKey
import platform.Contacts.CNContactIdentifierKey
import platform.Contacts.CNContactOrganizationNameKey
import platform.Contacts.CNContactPhoneNumbersKey
import platform.Contacts.CNContactSortOrder
import platform.Contacts.CNContactStore
import platform.Contacts.CNEntityType
import platform.Contacts.CNLabeledValue
import platform.Contacts.CNPhoneNumber
import platform.Foundation.NSError
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_global_queue
import kotlin.coroutines.resume

/**
 * iOS address book importer backed by Apple's `Contacts.framework`
 * (`CNContactStore`).
 *
 * Contacts stay in memory on this device for 1-tap friend invites and are
 * never uploaded in bulk. Requires `NSContactsUsageDescription` in
 * `iosApp/iosApp/Info.plist`.
 */
@OptIn(ExperimentalForeignApi::class)
class IosDeviceContactsImporter : DeviceContactsImporter {

    override suspend fun importContacts(): DeviceContactsResult {
        val store = CNContactStore()
        return when (CNContactStore.authorizationStatusForEntityType(CNEntityType.CNEntityTypeContacts)) {
            CNAuthorizationStatusAuthorized,
            CNAuthorizationStatusLimited,
            -> fetchContactsAsync(store)

            CNAuthorizationStatusDenied,
            CNAuthorizationStatusRestricted,
            -> DeviceContactsResult.PermissionDenied

            CNAuthorizationStatusNotDetermined -> {
                val granted = requestContactsAccess(store)
                if (granted) fetchContactsAsync(store) else DeviceContactsResult.PermissionDenied
            }

            else -> DeviceContactsResult.PermissionDenied
        }
    }

    private suspend fun requestContactsAccess(store: CNContactStore): Boolean =
        suspendCancellableCoroutine { cont ->
            var settled = false
            store.requestAccessForEntityType(CNEntityType.CNEntityTypeContacts) { granted, _ ->
                if (!settled && cont.isActive) {
                    settled = true
                    cont.resume(granted)
                }
            }
        }

    private suspend fun fetchContactsAsync(store: CNContactStore): DeviceContactsResult =
        suspendCancellableCoroutine { cont ->
            // Enumerate off the main queue so large iOS address books never block Compose frames.
            dispatch_async(dispatch_get_global_queue(0, 0u)) {
                val result = runCatching { enumerateContacts(store) }.getOrElse { err ->
                    DeviceContactsResult.Failed(
                        err.message?.takeIf { it.isNotBlank() } ?: "Could not read contacts.",
                    )
                }
                if (cont.isActive) {
                    cont.resume(result)
                }
            }
        }

    private fun enumerateContacts(store: CNContactStore): DeviceContactsResult {
        val keys: List<Any> = listOf(
            CNContactIdentifierKey,
            CNContactGivenNameKey,
            CNContactFamilyNameKey,
            CNContactOrganizationNameKey,
            CNContactPhoneNumbersKey,
            CNContactEmailAddressesKey,
        )
        val request = CNContactFetchRequest(keysToFetch = keys).apply {
            unifyResults = true
            sortOrder = CNContactSortOrder.CNContactSortOrderUserDefault
        }
        val raw = mutableListOf<DeviceContact>()
        memScoped {
            val err = alloc<ObjCObjectVar<NSError?>>()
            val ok = store.enumerateContactsWithFetchRequest(request, error = err.ptr) { contact, _ ->
                if (contact != null) {
                    raw += toDeviceContact(contact)
                }
            }
            if (!ok) {
                val msg = err.value?.localizedDescription?.takeIf { it.isNotBlank() }
                    ?: "Could not read contacts from this device."
                return DeviceContactsResult.Failed(msg)
            }
        }
        return DeviceContactsResult.Loaded(normalizeDeviceContacts(raw))
    }

    private fun toDeviceContact(contact: CNContact): DeviceContact {
        val phones = contact.phoneNumbers.mapNotNull { entry ->
            ((entry as? CNLabeledValue)?.value as? CNPhoneNumber)?.stringValue
        }
        val emails = contact.emailAddresses.mapNotNull { entry ->
            (entry as? CNLabeledValue)?.value as? String
        }
        return DeviceContact(
            id = contact.identifier,
            displayName = formatIosContactName(
                givenName = contact.givenName,
                familyName = contact.familyName,
                organizationName = contact.organizationName,
            ),
            phones = phones,
            emails = emails,
        )
    }
}
