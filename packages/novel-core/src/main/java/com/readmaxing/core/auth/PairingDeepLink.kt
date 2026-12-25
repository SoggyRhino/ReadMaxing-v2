package com.readmaxing.core.auth

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

sealed interface PairingLinkParseResult {
    data class Valid(
        val serverUrl: String,
        val code: String,
    ) : PairingLinkParseResult

    data class Invalid(
        val reason: String,
    ) : PairingLinkParseResult
}

/**
 * Parses and formats ReadMaxing pairing deep links.
 *
 * Contract:
 * `readmaxing://pair?url=<percent-encoded-worker-url>&code=<PAIRING-CODE>`
 */
object PairingDeepLink {
    const val SCHEME = "readmaxing"
    const val HOST = "pair"
    const val PARAM_URL = "url"
    const val PARAM_CODE = "code"

    private val CODE_CLEAN_REGEX = Regex("[^A-Za-z0-9]")
    private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "::1", "[::1]", "10.0.2.2")

    fun parse(rawUri: String?): PairingLinkParseResult {
        if (rawUri.isNullOrBlank()) {
            return PairingLinkParseResult.Invalid("Empty pairing link")
        }
        val uri = try {
            URI(rawUri.trim())
        } catch (_: Exception) {
            return PairingLinkParseResult.Invalid("Malformed pairing URI")
        }

        if (!SCHEME.equals(uri.scheme, ignoreCase = true) || !HOST.equals(uri.host, ignoreCase = true)) {
            return PairingLinkParseResult.Invalid("Expected readmaxing://pair link")
        }

        val params = parseQueryParams(uri.rawQuery)
        val rawUrl = params[PARAM_URL]?.trim()
        val rawCode = params[PARAM_CODE]?.trim()

        if (rawUrl.isNullOrEmpty()) {
            return PairingLinkParseResult.Invalid("Missing 'url' query parameter")
        }
        val normalizedUrl = normalizeServerUrl(rawUrl)
            ?: return PairingLinkParseResult.Invalid("Server URL must use https:// (or http:// for localhost/loopback)")

        if (rawCode.isNullOrEmpty()) {
            return PairingLinkParseResult.Invalid("Missing 'code' query parameter")
        }
        val formattedCode = normalizePairingCode(rawCode)
            ?: return PairingLinkParseResult.Invalid("Invalid pairing code format")

        return PairingLinkParseResult.Valid(
            serverUrl = normalizedUrl,
            code = formattedCode,
        )
    }

    fun build(serverUrl: String, code: String): String {
        val cleanUrl = normalizeServerUrl(serverUrl)
            ?: throw IllegalArgumentException("Invalid server URL: $serverUrl")
        val cleanCode = normalizePairingCode(code)
            ?: throw IllegalArgumentException("Invalid pairing code: $code")
        val encodedUrl = URLEncoder.encode(cleanUrl, StandardCharsets.UTF_8.name())
        val encodedCode = URLEncoder.encode(cleanCode, StandardCharsets.UTF_8.name())
        return "$SCHEME://$HOST?$PARAM_URL=$encodedUrl&$PARAM_CODE=$encodedCode"
    }

    fun normalizeServerUrl(rawUrl: String, allowCleartext: Boolean = false): String? {
        val trimmed = rawUrl.trim().trimEnd('/')
        val parsed = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = parsed.scheme?.lowercase() ?: return null
        val host = parsed.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        return when (scheme) {
            "https" -> trimmed
            "http" -> if (allowCleartext || host in LOOPBACK_HOSTS) trimmed else null
            else -> null
        }
    }

    fun normalizePairingCode(rawCode: String): String? {
        val stripped = CODE_CLEAN_REGEX.replace(rawCode.trim(), "").uppercase()
        if (stripped.length != 8) return null
        return "${stripped.substring(0, 4)}-${stripped.substring(4, 8)}"
    }

    private fun parseQueryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val result = linkedMapOf<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isBlank()) continue
            val idx = pair.indexOf('=')
            val key = if (idx >= 0) pair.substring(0, idx) else pair
            val value = if (idx >= 0) pair.substring(idx + 1) else ""
            val decodedKey = URLDecoder.decode(key, StandardCharsets.UTF_8.name())
            val decodedValue = URLDecoder.decode(value, StandardCharsets.UTF_8.name())
            result[decodedKey] = decodedValue
        }
        return result
    }
}
