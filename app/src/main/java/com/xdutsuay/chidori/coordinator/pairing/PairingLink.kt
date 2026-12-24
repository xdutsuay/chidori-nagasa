package com.xdutsuay.chidori.coordinator.pairing

import com.xdutsuay.chidori.R
import com.xdutsuay.chidori.coordinator.model.InstanceId
import com.xdutsuay.chidori.coordinator.model.ProtocolVersion
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Locale

private const val SCHEME = "chidori"
private const val AUTHORITY = "pair"
private const val FORMAT_VERSION = "1"
private const val MAX_LINK_LENGTH = 2048
private const val MAX_NAME_LENGTH = 64
private const val MAX_INSTANCE_ID_LENGTH = 128
private const val MAX_PV_LENGTH = 32
private const val CODE_MIN_LENGTH = 22
private const val CODE_MAX_LENGTH = 128
/** Desktop clock is authoritative within ±60 s (PAIRING-LINK-QR-SPEC.md §2.2). */
private const val CLOCK_SKEW_SECONDS = 60L

private val KNOWN_KEYS = setOf(
    "v", "host", "port", "instance_id", "name", "pv", "exp", "code",
)

private val SECRET_KEYS = setOf(
    "auth_token", "token", "secret", "api_key", "password", "data_plane_token",
)

/**
 * A validated `chidori://pair` one-time pairing link (PAIRING-LINK-QR-SPEC.md §1.2).
 * [code] is a short-lived pairing challenge — never an `auth_token` — and must
 * never be logged or persisted.
 */
data class PairingLink(
    val host: String,
    val port: Int,
    val instanceId: InstanceId,
    val name: String?,
    val protocolVersion: ProtocolVersion?,
    val expEpochSeconds: Long,
    val code: String,
) {
    val address: String get() = "$host:$port"
    val displayName: String get() = name ?: address

    /**
     * `pv` is only a pre-flight hint; `GET /version` remains authoritative
     * (spec §1.2). Flag an unsupported *major* version so `pv=9.9.9` surfaces
     * an honest update-required error, while a compatible minor bump such as
     * `1.3.0` against a `1.2.0` client doesn't produce a false mismatch.
     */
    fun isUnsupportedVersionHint(
        current: ProtocolVersion = ProtocolVersion.CURRENT,
    ): Boolean {
        val hint = protocolVersion?.value?.substringBefore('.')?.toIntOrNull() ?: return false
        val client = current.value.substringBefore('.').toIntOrNull() ?: return false
        return hint != client
    }

    companion object {
        /**
         * Strict, pure parser for the proposed link format:
         * `chidori://pair?v=1&host=<LAN IPv4>&port=8027&instance_id=<id>`
         * `&name=<url-encoded>&pv=<semver>&exp=<epoch seconds>&code=<base64url>`.
         *
         * [nowEpochSeconds] is injectable for boundary tests. Trims outer
         * whitespace so pasted links and QR payloads share one path.
         */
        fun parse(
            raw: String?,
            nowEpochSeconds: Long = System.currentTimeMillis() / 1_000L,
        ): PairingLinkResult {
            val text = raw?.trim()
            if (text.isNullOrEmpty()) return PairingLinkResult.Invalid(PairingLinkError.MALFORMED)
            if (text.length > MAX_LINK_LENGTH) return PairingLinkResult.Invalid(PairingLinkError.TOO_LONG)
            if (text.any { it.isISOControl() || it.isWhitespace() || it == '#' }) {
                return PairingLinkResult.Invalid(PairingLinkError.MALFORMED)
            }

            val schemeEnd = text.indexOf("://")
            if (schemeEnd < 0 || text.substring(0, schemeEnd) != SCHEME) {
                return PairingLinkResult.Invalid(PairingLinkError.WRONG_TARGET)
            }
            val afterScheme = text.substring(schemeEnd + 3)
            val authorityEnd = afterScheme.indexOfFirst { it == '/' || it == '?' || it == '#' }
            val authority = if (authorityEnd < 0) afterScheme else afterScheme.substring(0, authorityEnd)
            if (authority != AUTHORITY) return PairingLinkResult.Invalid(PairingLinkError.WRONG_TARGET)
            if (authorityEnd < 0 || afterScheme[authorityEnd] != '?') {
                return PairingLinkResult.Invalid(PairingLinkError.MALFORMED)
            }
            val query = afterScheme.substring(authorityEnd + 1)
            if (query.isEmpty()) return PairingLinkResult.Invalid(PairingLinkError.MALFORMED)

            val params = LinkedHashMap<String, String>(KNOWN_KEYS.size)
            for (segment in query.split('&')) {
                if (segment.isEmpty()) return PairingLinkResult.Invalid(PairingLinkError.MALFORMED)
                val eq = segment.indexOf('=')
                if (eq <= 0 || segment.indexOf('=', eq + 1) >= 0) {
                    return PairingLinkResult.Invalid(PairingLinkError.MALFORMED)
                }
                val key = segment.substring(0, eq)
                val rawValue = segment.substring(eq + 1)
                // Check secret-bearing keys before anything else so a rejected
                // link never reveals its values or triggers a network call.
                if (isSecretKey(key)) {
                    return PairingLinkResult.Invalid(PairingLinkError.CONTAINS_SECRET)
                }
                if (key.any { it !in 'a'..'z' && it != '_' }) {
                    return PairingLinkResult.Invalid(PairingLinkError.UNEXPECTED_PARAM)
                }
                if (key !in KNOWN_KEYS) {
                    return PairingLinkResult.Invalid(PairingLinkError.UNEXPECTED_PARAM)
                }
                if (params.containsKey(key)) {
                    return PairingLinkResult.Invalid(PairingLinkError.DUPLICATE_PARAM)
                }
                val value = decodePercent(rawValue)
                    ?: return PairingLinkResult.Invalid(PairingLinkError.MALFORMED)
                params[key] = value
            }

            for (required in listOf("v", "host", "port", "instance_id", "exp", "code")) {
                if (!params.containsKey(required)) {
                    return PairingLinkResult.Invalid(
                        PairingLinkError.MISSING_PARAM,
                        listOf(required),
                    )
                }
            }

            val version = params.getValue("v")
            if (version != FORMAT_VERSION) {
                val safeVersion = version.takeIf { it.length <= 16 && it.all { c -> c.isLetterOrDigit() || c in "._-" } }
                    ?: "unknown"
                return PairingLinkResult.Invalid(
                    PairingLinkError.UNSUPPORTED_FORMAT,
                    listOf(safeVersion),
                )
            }

            val host = params.getValue("host")
            if (!isLanIpv4(host)) {
                return PairingLinkResult.Invalid(PairingLinkError.INVALID_HOST)
            }

            val portText = params.getValue("port")
            // Canonical port string only: leading zeros like 08027 are rejected.
            val port = portText.takeIf { it == ProtocolVersion.DEFAULT_COMPANION_PORT.toString() }?.toIntOrNull()
            if (port == null || port !in 1..65535) {
                return PairingLinkResult.Invalid(
                    PairingLinkError.INVALID_PORT,
                    listOf(ProtocolVersion.DEFAULT_COMPANION_PORT.toString()),
                )
            }

            val instanceId = params.getValue("instance_id")
            if (instanceId.isEmpty() || instanceId.length > MAX_INSTANCE_ID_LENGTH ||
                instanceId.any { it !in 'A'..'Z' && it !in 'a'..'z' && it !in '0'..'9' && it !in "._:-" }
            ) {
                return PairingLinkResult.Invalid(PairingLinkError.INVALID_INSTANCE_ID)
            }

            val rawName = params["name"]
            val name = when {
                rawName == null -> null
                isValidName(rawName) -> rawName
                else -> return PairingLinkResult.Invalid(PairingLinkError.INVALID_NAME)
            }

            val rawPv = params["pv"]
            val pv = when {
                rawPv == null -> null
                rawPv.length <= MAX_PV_LENGTH && SEMVER.matches(rawPv) -> ProtocolVersion(rawPv)
                else -> return PairingLinkResult.Invalid(PairingLinkError.INVALID_PV)
            }

            val expText = params.getValue("exp")
            val exp = expText.toLongOrNull()
            if (exp == null || expText.length > 19 || exp <= 0L) {
                return PairingLinkResult.Invalid(PairingLinkError.INVALID_EXPIRY)
            }
            if (exp < nowEpochSeconds - CLOCK_SKEW_SECONDS) {
                return PairingLinkResult.Invalid(PairingLinkError.EXPIRED)
            }

            val code = params.getValue("code")
            if (code.length !in CODE_MIN_LENGTH..CODE_MAX_LENGTH ||
                code.any { it !in 'A'..'Z' && it !in 'a'..'z' && it !in '0'..'9' && it != '_' && it != '-' }
            ) {
                return PairingLinkResult.Invalid(PairingLinkError.INVALID_CODE)
            }

            return PairingLinkResult.Valid(
                PairingLink(
                    host = host,
                    port = port,
                    instanceId = InstanceId(instanceId),
                    name = name,
                    protocolVersion = pv,
                    expEpochSeconds = exp,
                    code = code,
                )
            )
        }
    }
}

/** Why a link was rejected; [messageRes] points into `strings_pairing_link.xml`. */
enum class PairingLinkError(val messageRes: Int) {
    TOO_LONG(R.string.pairing_link_error_too_long),
    MALFORMED(R.string.pairing_link_error_malformed),
    WRONG_TARGET(R.string.pairing_link_error_wrong_target),
    CONTAINS_SECRET(R.string.pairing_link_error_contains_secret),
    DUPLICATE_PARAM(R.string.pairing_link_error_duplicate_param),
    UNEXPECTED_PARAM(R.string.pairing_link_error_unexpected_param),
    UNSUPPORTED_FORMAT(R.string.pairing_link_error_unsupported_format),
    MISSING_PARAM(R.string.pairing_link_error_missing_param),
    INVALID_HOST(R.string.pairing_link_error_invalid_host),
    INVALID_PORT(R.string.pairing_link_error_invalid_port),
    INVALID_INSTANCE_ID(R.string.pairing_link_error_invalid_instance_id),
    INVALID_NAME(R.string.pairing_link_error_invalid_name),
    INVALID_PV(R.string.pairing_link_error_invalid_pv),
    INVALID_EXPIRY(R.string.pairing_link_error_invalid_exp),
    EXPIRED(R.string.pairing_link_error_expired),
    INVALID_CODE(R.string.pairing_link_error_invalid_code),
    ;
}

/** Sealed result of [PairingLink.parse] — never carries the raw link or code. */
sealed interface PairingLinkResult {
    data class Valid(val link: PairingLink) : PairingLinkResult

    data class Invalid(
        val reason: PairingLinkError,
        val args: List<String> = emptyList(),
    ) : PairingLinkResult {
        /** Human-readable, secret-free message resolved through a string lookup. */
        fun message(stringFor: (Int) -> String): String {
            val template = stringFor(reason.messageRes)
            return if (args.isEmpty()) {
                template
            } else {
                String.format(Locale.US, template, *args.toTypedArray())
            }
        }
    }
}

/**
 * Process-wide pending slot for a `chidori://pair` deep link arriving before
 * the Chidori surface is created (mirrors `NeedsYouPendingHold`). Holds only
 * the raw URI in memory, never persisted or logged, and is consumed once.
 */
internal object PairingLinkPendingHold {
    @Volatile
    private var pending: String? = null

    fun offer(raw: String) {
        pending = raw
    }

    fun take(): String? {
        val value = pending ?: return null
        pending = null
        return value
    }

    fun clear() {
        pending = null
    }
}

private val SEMVER = Regex("""[0-9]+\.[0-9]+\.[0-9]+""")

private fun isSecretKey(key: String): Boolean {
    val lower = key.lowercase(Locale.US)
    if (lower in SECRET_KEYS) return true
    val decoded = decodePercent(key)?.lowercase(Locale.US)
    return decoded != null && decoded in SECRET_KEYS
}

/** Strict percent-decoding: rejects bad `%` escapes, raw non-ASCII and bad UTF-8. */
private fun decodePercent(input: String): String? {
    val bytes = ByteArrayOutputStream(input.length)
    var i = 0
    while (i < input.length) {
        val c = input[i]
        when {
            c == '%' -> {
                if (i + 2 >= input.length) return null
                val hi = hexDigit(input[i + 1]) ?: return null
                val lo = hexDigit(input[i + 2]) ?: return null
                bytes.write((hi shl 4) or lo)
                i += 3
            }
            c.code <= 0x7F -> {
                bytes.write(c.code)
                i++
            }
            else -> return null
        }
    }
    return try {
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes.toByteArray()))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }
}

private fun hexDigit(c: Char): Int? = when (c) {
    in '0'..'9' -> c - '0'
    in 'a'..'f' -> c - 'a' + 10
    in 'A'..'F' -> c - 'A' + 10
    else -> null
}

/** LAN-only IPv4 (10/8, 172.16/12, 192.168/16); loopback, link-local and public rejected. */
private fun isLanIpv4(host: String): Boolean {
    val parts = host.split('.')
    if (parts.size != 4) return false
    val octets = IntArray(4)
    for (i in 0..3) {
        val part = parts[i]
        if (part.isEmpty() || part.length > 3) return false
        if (part.length > 1 && part[0] == '0') return false
        if (part.any { it !in '0'..'9' }) return false
        octets[i] = part.toIntOrNull() ?: return false
        if (octets[i] > 255) return false
    }
    return when {
        octets[0] == 10 -> true
        octets[0] == 172 && octets[1] in 16..31 -> true
        octets[0] == 192 && octets[1] == 168 -> true
        else -> false
    }
}

private fun isValidName(name: String): Boolean =
    name.isNotEmpty() && name.length <= MAX_NAME_LENGTH &&
        name.trim() == name &&
        name.none { ch ->
            Character.isISOControl(ch) ||
                Character.getType(ch) == Character.FORMAT.toInt() ||
                ch in "<>\"'\\`{}"
        }
