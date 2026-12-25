package com.hmy0901.yuadl.core.network

import com.hmy0901.yuadl.core.model.Platform
import java.util.concurrent.ConcurrentHashMap

/**
 * Provides platform session cookies stored encrypted on device.
 * Implementations MUST never log cookie values or transmit them to third parties.
 */
interface CookieProvider {
    suspend fun getCookieHeader(platform: Platform): String?
    suspend fun saveCookieHeader(platform: Platform, cookieHeader: String)
    suspend fun clearCookies(platform: Platform)
    suspend fun hasCookies(platform: Platform): Boolean
}

class InMemoryCookieProvider : CookieProvider {
    private val map = ConcurrentHashMap<Platform, String>()

    override suspend fun getCookieHeader(platform: Platform): String? = map[platform]?.takeIf { it.isNotBlank() }

    override suspend fun saveCookieHeader(platform: Platform, cookieHeader: String) {
        if (cookieHeader.isBlank()) map.remove(platform) else map[platform] = cookieHeader.trim()
    }

    override suspend fun clearCookies(platform: Platform) {
        map.remove(platform)
    }

    override suspend fun hasCookies(platform: Platform): Boolean = !map[platform].isNullOrBlank()
}

interface UpdateAuthProvider {
    suspend fun getReadOnlyToken(): String?
    suspend fun saveReadOnlyToken(token: String)
    suspend fun clearToken()
    suspend fun hasToken(): Boolean
}

class InMemoryUpdateAuthProvider : UpdateAuthProvider {
    @Volatile
    private var token: String? = null

    override suspend fun getReadOnlyToken(): String? = token?.takeIf { it.isNotBlank() }
    override suspend fun saveReadOnlyToken(token: String) {
        this.token = token.trim().ifBlank { null }
    }
    override suspend fun clearToken() {
        token = null
    }
    override suspend fun hasToken(): Boolean = !token.isNullOrBlank()
}

object SecretRedactor {
    private val sensitiveHeaderNames = setOf("cookie", "set-cookie", "authorization", "x-auth-token")

    fun redactHeaders(headers: Map<String, String>): Map<String, String> =
        headers.mapValues { (k, v) ->
            if (k.lowercase() in sensitiveHeaderNames) "<REDACTED>" else v
        }
}
