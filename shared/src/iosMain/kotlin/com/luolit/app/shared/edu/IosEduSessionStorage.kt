@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package com.luolit.app.shared.edu

import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.NSUserDefaults
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecItemUpdate
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleWhenUnlockedThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecReturnData
import platform.Security.kSecValueData

internal class IosEduSessionStorage : EduSessionStorage {
    private val defaults = NSUserDefaults.standardUserDefaults

    override fun restore(): EduSession? {
        val id = defaults.stringForKey(SESSION_ID_KEY) ?: return null
        if (id == EXPIRED_ID) return EduSession.Expired
        return restoreActive()?.takeIf { it.id.value == id }
    }

    private fun restoreActive(): EduSession.Active? = withKeychainQuery { query ->
        CFDictionarySetValue(query, kSecReturnData, kCFBooleanTrue)
        memScoped {
            val result = alloc<CFTypeRefVar>()
            result.value = null
            when (SecItemCopyMatching(query, result.ptr)) {
                errSecItemNotFound -> null
                errSecSuccess -> {
                    val json = (CFBridgingRelease(result.value) as? NSData)?.utf8String()
                        ?: throw storageFailure()
                    try {
                        Json.decodeFromString(EduSession.Active.serializer(), json)
                    } catch (_: SerializationException) {
                        throw storageFailure()
                    } catch (_: IllegalArgumentException) {
                        throw storageFailure()
                    }
                }
                else -> throw storageFailure()
            }
        }
    }

    override fun write(session: EduSession?) {
        if (session is EduSession.Active) {
            writeActive(session)
            defaults.setObject(session.id.value, forKey = SESSION_ID_KEY)
        } else {
            // 先撤销本地使用许可，Keychain 删除遇到错误或应用被卸载时也不会恢复旧会话。
            if (session == EduSession.Expired) defaults.setObject(EXPIRED_ID, forKey = SESSION_ID_KEY)
            else defaults.removeObjectForKey(SESSION_ID_KEY)
            withKeychainQuery { query ->
                when (SecItemDelete(query)) {
                    errSecSuccess, errSecItemNotFound -> Unit
                    else -> throw storageFailure()
                }
            }
        }
    }

    private fun writeActive(session: EduSession.Active) = withKeychainQuery { query ->
        val data = Json.encodeToString(EduSession.Active.serializer(), session).utf8Data()
        withCfDictionary { value ->
            val retained = CFBridgingRetain(data)
            try {
                CFDictionarySetValue(value, kSecValueData, retained)
                CFDictionarySetValue(value, kSecAttrAccessible, kSecAttrAccessibleWhenUnlockedThisDeviceOnly)
                when (SecItemUpdate(query, value)) {
                    errSecSuccess -> Unit
                    errSecItemNotFound -> {
                        CFDictionarySetValue(query, kSecValueData, retained)
                        CFDictionarySetValue(query, kSecAttrAccessible, kSecAttrAccessibleWhenUnlockedThisDeviceOnly)
                        if (SecItemAdd(query, null) != errSecSuccess) throw storageFailure()
                    }
                    else -> throw storageFailure()
                }
            } finally {
                CFRelease(retained)
            }
        }
    }

    private inline fun <T> withKeychainQuery(block: (CFMutableDictionaryRef) -> T): T =
        withCfDictionary { query ->
            val service = CFBridgingRetain("com.luolit.app.edu")
            val account = CFBridgingRetain("session")
            try {
                CFDictionarySetValue(query, kSecClass, kSecClassGenericPassword)
                CFDictionarySetValue(query, kSecAttrService, service)
                CFDictionarySetValue(query, kSecAttrAccount, account)
                block(query)
            } finally {
                CFRelease(account)
                CFRelease(service)
            }
        }

    private companion object {
        const val SESSION_ID_KEY = "eduTimetable.sessionId"
        const val EXPIRED_ID = "expired"
    }
}

private inline fun <T> withCfDictionary(block: (CFMutableDictionaryRef) -> T): T {
    val dictionary = CFDictionaryCreateMutable(
        null, 0L, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr,
    ) ?: throw storageFailure()
    try {
        return block(dictionary)
    } finally {
        CFRelease(dictionary)
    }
}

internal fun storageFailure() = IllegalStateException("无法访问本机教务数据")
