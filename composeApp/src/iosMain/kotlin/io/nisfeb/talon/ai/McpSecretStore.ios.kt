package io.nisfeb.talon.ai

import io.nisfeb.talon.util.toByteArray
import io.nisfeb.talon.util.toNSData
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFAllocatorDefault
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecItemUpdate
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData

/**
 * iOS [McpSecretStore] backed by Apple Keychain (`Security.SecItem*`) as
 * `kSecClassGenericPassword` entries scoped to [service] and keyed by
 * `kSecAttrAccount = serverId`.
 */
@OptIn(ExperimentalForeignApi::class)
class IosMcpSecretStore(
    private val service: String = DEFAULT_SERVICE,
) : McpSecretStore {

    private val lock = SynchronizedObject()

    override fun get(serverId: String): McpServerSecrets = synchronized(lock) {
        val raw = readKeychain(serverId) ?: return@synchronized McpServerSecrets.Empty
        runCatching { JSON.decodeFromString<McpServerSecrets>(raw) }
            .getOrDefault(McpServerSecrets.Empty)
    }

    override fun put(serverId: String, secrets: McpServerSecrets): Boolean = synchronized(lock) {
        if (!secrets.hasAnySecret) {
            return@synchronized deleteKeychain(serverId)
        }
        val encoded = runCatching { JSON.encodeToString(secrets) }.getOrNull() ?: return@synchronized false
        writeKeychain(serverId, encoded)
    }

    override fun remove(serverId: String) {
        synchronized(lock) { deleteKeychain(serverId) }
    }

    override fun clear() {
        synchronized(lock) {
            val serviceRef = CFBridgingRetain(service)
            val query = CFDictionaryCreateMutable(
                kCFAllocatorDefault,
                2,
                kCFTypeDictionaryKeyCallBacks.ptr,
                kCFTypeDictionaryValueCallBacks.ptr,
            )
            try {
                CFDictionaryAddValue(query, kSecClass, kSecClassGenericPassword)
                CFDictionaryAddValue(query, kSecAttrService, serviceRef)
                SecItemDelete(query)
            } finally {
                if (query != null) CFRelease(query)
                if (serviceRef != null) CFRelease(serviceRef)
            }
        }
    }

    internal fun readKeychain(account: String): String? = memScoped {
        val serviceRef = CFBridgingRetain(service)
        val accountRef = CFBridgingRetain(account)
        val query = CFDictionaryCreateMutable(
            kCFAllocatorDefault,
            5,
            kCFTypeDictionaryKeyCallBacks.ptr,
            kCFTypeDictionaryValueCallBacks.ptr,
        )
        try {
            CFDictionaryAddValue(query, kSecClass, kSecClassGenericPassword)
            CFDictionaryAddValue(query, kSecAttrService, serviceRef)
            CFDictionaryAddValue(query, kSecAttrAccount, accountRef)
            CFDictionaryAddValue(query, kSecReturnData, kCFBooleanTrue)
            CFDictionaryAddValue(query, kSecMatchLimit, kSecMatchLimitOne)

            val resultRef = alloc<CFTypeRefVar>()
            val status = SecItemCopyMatching(query, resultRef.ptr)
            if (status != errSecSuccess) return null
            val data = CFBridgingRelease(resultRef.value) as? NSData ?: return null
            data.toByteArray().decodeToString()
        } finally {
            if (query != null) CFRelease(query)
            if (serviceRef != null) CFRelease(serviceRef)
            if (accountRef != null) CFRelease(accountRef)
        }
    }

    internal fun writeKeychain(account: String, value: String): Boolean {
        val nsData = value.encodeToByteArray().toNSData()
        val serviceRef = CFBridgingRetain(service)
        val accountRef = CFBridgingRetain(account)
        val dataRef: CFTypeRef? = CFBridgingRetain(nsData)

        val query = CFDictionaryCreateMutable(
            kCFAllocatorDefault,
            3,
            kCFTypeDictionaryKeyCallBacks.ptr,
            kCFTypeDictionaryValueCallBacks.ptr,
        )
        val attrsToUpdate = CFDictionaryCreateMutable(
            kCFAllocatorDefault,
            2,
            kCFTypeDictionaryKeyCallBacks.ptr,
            kCFTypeDictionaryValueCallBacks.ptr,
        )
        return try {
            CFDictionaryAddValue(query, kSecClass, kSecClassGenericPassword)
            CFDictionaryAddValue(query, kSecAttrService, serviceRef)
            CFDictionaryAddValue(query, kSecAttrAccount, accountRef)

            CFDictionaryAddValue(attrsToUpdate, kSecValueData, dataRef)
            CFDictionaryAddValue(attrsToUpdate, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)

            val updateStatus = SecItemUpdate(query, attrsToUpdate)
            when (updateStatus) {
                errSecSuccess -> true
                errSecItemNotFound -> {
                    val addQuery = CFDictionaryCreateMutable(
                        kCFAllocatorDefault,
                        5,
                        kCFTypeDictionaryKeyCallBacks.ptr,
                        kCFTypeDictionaryValueCallBacks.ptr,
                    )
                    try {
                        CFDictionaryAddValue(addQuery, kSecClass, kSecClassGenericPassword)
                        CFDictionaryAddValue(addQuery, kSecAttrService, serviceRef)
                        CFDictionaryAddValue(addQuery, kSecAttrAccount, accountRef)
                        CFDictionaryAddValue(addQuery, kSecValueData, dataRef)
                        CFDictionaryAddValue(addQuery, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
                        SecItemAdd(addQuery, null) == errSecSuccess
                    } finally {
                        if (addQuery != null) CFRelease(addQuery)
                    }
                }
                else -> false
            }
        } finally {
            if (query != null) CFRelease(query)
            if (attrsToUpdate != null) CFRelease(attrsToUpdate)
            if (serviceRef != null) CFRelease(serviceRef)
            if (accountRef != null) CFRelease(accountRef)
            if (dataRef != null) CFRelease(dataRef)
        }
    }

    internal fun deleteKeychain(account: String): Boolean {
        val serviceRef = CFBridgingRetain(service)
        val accountRef = CFBridgingRetain(account)
        val query = CFDictionaryCreateMutable(
            kCFAllocatorDefault,
            3,
            kCFTypeDictionaryKeyCallBacks.ptr,
            kCFTypeDictionaryValueCallBacks.ptr,
        )
        return try {
            CFDictionaryAddValue(query, kSecClass, kSecClassGenericPassword)
            CFDictionaryAddValue(query, kSecAttrService, serviceRef)
            CFDictionaryAddValue(query, kSecAttrAccount, accountRef)
            val status = SecItemDelete(query)
            status == errSecSuccess || status == errSecItemNotFound
        } finally {
            if (query != null) CFRelease(query)
            if (serviceRef != null) CFRelease(serviceRef)
            if (accountRef != null) CFRelease(accountRef)
        }
    }

    private companion object {
        private const val DEFAULT_SERVICE = "io.nisfeb.talon.mcp"
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    }
}

actual fun createMcpSecretStore(): McpSecretStore = IosMcpSecretStore()
