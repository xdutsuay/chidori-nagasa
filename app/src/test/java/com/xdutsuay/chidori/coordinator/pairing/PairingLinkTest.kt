package com.xdutsuay.chidori.coordinator.pairing

import com.xdutsuay.chidori.coordinator.model.InstanceId
import com.xdutsuay.chidori.coordinator.model.ProtocolVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure coverage for the strict `chidori://pair` parser (S6a,
 * PAIRING-LINK-QR-SPEC.md §1.2/§2.2). No Android framework / Robolectric.
 */
class PairingLinkTest {

    private val now = 1_800_000_000L
    private val code = "k9VvQ2mR7xL4bN8wT1pZ0A" // 22 base64url chars = 132 bits
    private val instanceId = "4f3a9c12-8b6e-4d05-9a11-2c7e6b8f1d03"

    private fun uri(vararg pairs: Pair<String, String?>): String =
        "chidori://pair?" + pairs.joinToString("&") { (key, value) ->
            if (value == null) key else "$key=$value"
        }

    private fun validLink(): String = uri(
        "v" to "1",
        "host" to "192.168.1.23",
        "port" to "8027",
        "instance_id" to instanceId,
        "name" to "Studio-MacBook",
        "pv" to "1.3.0",
        "exp" to (now + 300L).toString(),
        "code" to code,
    )

    private fun parse(raw: String): PairingLinkResult = PairingLink.parse(raw, nowEpochSeconds = now)

    private fun expectInvalid(raw: String, expected: PairingLinkError): PairingLinkResult.Invalid {
        val result = parse(raw)
        assertTrue("Expected $expected for [$raw], got $result", result is PairingLinkResult.Invalid)
        val invalid = result as PairingLinkResult.Invalid
        assertEquals(expected, invalid.reason)
        return invalid
    }

    @Test
    fun `valid link parses every field and derives address and display name`() {
        val result = parse(validLink())
        assertTrue(result is PairingLinkResult.Valid)
        val link = (result as PairingLinkResult.Valid).link
        assertEquals("192.168.1.23", link.host)
        assertEquals(8027, link.port)
        assertEquals(InstanceId(instanceId), link.instanceId)
        assertEquals("Studio-MacBook", link.name)
        assertEquals(ProtocolVersion("1.3.0"), link.protocolVersion)
        assertEquals(now + 300L, link.expEpochSeconds)
        assertEquals(code, link.code)
        assertEquals("192.168.1.23:8027", link.address)
        assertEquals("Studio-MacBook", link.displayName)
        assertFalse(link.isUnsupportedVersionHint())
    }

    @Test
    fun `optional name and pv may be omitted`() {
        val result = parse(
            uri(
                "v" to "1",
                "host" to "192.168.1.23",
                "port" to "8027",
                "instance_id" to instanceId,
                "exp" to (now + 300L).toString(),
                "code" to code,
            )
        )
        assertTrue(result is PairingLinkResult.Valid)
        val link = (result as PairingLinkResult.Valid).link
        assertNull(link.name)
        assertNull(link.protocolVersion)
        assertEquals("192.168.1.23:8027", link.displayName)
        assertFalse(link.isUnsupportedVersionHint())
    }

    @Test
    fun `outer whitespace is trimmed for paste and QR payloads`() {
        assertTrue(parse("  \n ${validLink()} \t ") is PairingLinkResult.Valid)
    }

    @Test
    fun `percent encoded UTF-8 name decodes cleanly`() {
        val raw = validLink().replace("name=Studio-MacBook", "name=Studio%20MacBook%20%E2%9C%93")
        val result = parse(raw)
        assertTrue(result is PairingLinkResult.Valid)
        assertEquals("Studio MacBook ✓", (result as PairingLinkResult.Valid).link.name)
    }

    @Test
    fun `only private LAN IPv4 ranges are accepted`() {
        for (host in listOf("10.0.0.1", "10.255.255.254", "172.16.0.1", "172.31.255.254", "192.168.0.1", "192.168.1.23")) {
            val result = parse(validLink().replace("host=192.168.1.23", "host=$host"))
            assertTrue("Expected LAN host $host to parse", result is PairingLinkResult.Valid)
            assertEquals(host, (result as PairingLinkResult.Valid).link.host)
        }
    }

    @Test
    fun `loopback unspecified link local public and hostnames are rejected`() {
        val badHosts = listOf(
            "127.0.0.1", "127.1.2.3", "0.0.0.0", "8.8.8.8", "172.15.255.255",
            "172.32.0.1", "192.169.0.1", "169.254.1.1", "192.168.1.256",
            "192.168.01.2", "192.168.1", "192.168.1.1:8027", "localhost",
            "studio.local", "::1", "[::1]",
        )
        for (host in badHosts) {
            expectInvalid(validLink().replace("host=192.168.1.23", "host=$host"), PairingLinkError.INVALID_HOST)
        }
    }

    @Test
    fun `wrong scheme authority path userinfo and fragment are rejected`() {
        expectInvalid(validLink().replaceFirst("chidori", "https"), PairingLinkError.WRONG_TARGET)
        expectInvalid(validLink().replaceFirst("chidori", "chidori-nagasa"), PairingLinkError.WRONG_TARGET)
        expectInvalid(validLink().replace("chidori://pair", "chidori://other"), PairingLinkError.WRONG_TARGET)
        expectInvalid(validLink().replace("chidori://pair", "chidori://pair:8027"), PairingLinkError.WRONG_TARGET)
        expectInvalid(validLink().replace("chidori://pair", "chidori://user@pair"), PairingLinkError.WRONG_TARGET)
        expectInvalid(validLink().replace("chidori://pair?", "chidori://pair/extra?"), PairingLinkError.MALFORMED)
        expectInvalid(validLink() + "#fragment", PairingLinkError.MALFORMED)
        expectInvalid("chidori://pair", PairingLinkError.MALFORMED)
    }

    @Test
    fun `missing required params are rejected by name`() {
        for (key in listOf("v", "host", "port", "instance_id", "exp", "code")) {
            val query = validLink().substringAfter('?')
            val missing = "chidori://pair?" +
                query.split('&').filterNot { it.startsWith("$key=") }.joinToString("&")
            val invalid = expectInvalid(missing, PairingLinkError.MISSING_PARAM)
            assertEquals(listOf(key), invalid.args)
        }
    }

    @Test
    fun `duplicate params are rejected`() {
        expectInvalid("${validLink()}&host=192.168.1.24", PairingLinkError.DUPLICATE_PARAM)
        expectInvalid("${validLink()}&code=$code", PairingLinkError.DUPLICATE_PARAM)
        expectInvalid("${validLink()}&", PairingLinkError.MALFORMED)
        expectInvalid("${validLink()}&&v=1", PairingLinkError.MALFORMED)
    }

    @Test
    fun `unexpected query keys are rejected`() {
        expectInvalid("${validLink()}&extra=harmless", PairingLinkError.UNEXPECTED_PARAM)
        expectInvalid("${validLink()}&V=1", PairingLinkError.UNEXPECTED_PARAM)
        expectInvalid(validLink().replace("v=1", "V=1"), PairingLinkError.UNEXPECTED_PARAM)
    }

    @Test
    fun `secret bearing keys are rejected without exposing their values`() {
        val secretValue = "SUPER_SECRET_BEARER_VALUE"
        for (key in listOf("auth_token", "token", "secret", "api_key", "password", "data_plane_token")) {
            val invalid = expectInvalid("${validLink()}&$key=$secretValue", PairingLinkError.CONTAINS_SECRET)
            val message = invalid.message { it.toString() }
            assertFalse(message.contains(secretValue))
            assertFalse(message.contains(code))
        }
        // Percent-encoded key names cannot bypass the check.
        expectInvalid("${validLink()}&auth%5Ftoken=$secretValue", PairingLinkError.CONTAINS_SECRET)
    }

    @Test
    fun `unknown format version is rejected`() {
        val invalid = expectInvalid(validLink().replace("v=1", "v=2"), PairingLinkError.UNSUPPORTED_FORMAT)
        assertEquals(listOf("2"), invalid.args)
    }

    @Test
    fun `non 8027 or out of range ports are rejected`() {
        for (port in listOf("8080", "0", "65536", "08027", "-1", "abc", "8027.0")) {
            expectInvalid(validLink().replace("port=8027", "port=$port"), PairingLinkError.INVALID_PORT)
        }
    }

    @Test
    fun `expiry boundary allows 60 seconds of clock skew and rejects older`() {
        assertTrue(parse(validLink().replace("exp=${now + 300}", "exp=${now - 60}")) is PairingLinkResult.Valid)
        assertTrue(parse(validLink().replace("exp=${now + 300}", "exp=$now")) is PairingLinkResult.Valid)
        expectInvalid(validLink().replace("exp=${now + 300}", "exp=${now - 61}"), PairingLinkError.EXPIRED)
        expectInvalid(validLink().replace("exp=${now + 300}", "exp=0"), PairingLinkError.INVALID_EXPIRY)
        expectInvalid(validLink().replace("exp=${now + 300}", "exp=-5"), PairingLinkError.INVALID_EXPIRY)
        expectInvalid(validLink().replace("exp=${now + 300}", "exp=not-a-number"), PairingLinkError.INVALID_EXPIRY)
        expectInvalid(validLink().replace("exp=${now + 300}", "exp=99999999999999999999"), PairingLinkError.INVALID_EXPIRY)
    }

    @Test
    fun `malformed code is rejected`() {
        expectInvalid(validLink().replace(code, code.take(21)), PairingLinkError.INVALID_CODE)
        expectInvalid(validLink().replace(code, code + "%3D"), PairingLinkError.INVALID_CODE)
        expectInvalid(validLink().replace(code, code + "+/"), PairingLinkError.INVALID_CODE)
        expectInvalid(validLink().replace(code, "a".repeat(129)), PairingLinkError.INVALID_CODE)
        expectInvalid(validLink().replace(code, ""), PairingLinkError.INVALID_CODE)
    }

    @Test
    fun `invalid instance id and malformed pv or percent encoding are rejected`() {
        expectInvalid(validLink().replace(instanceId, ""), PairingLinkError.INVALID_INSTANCE_ID)
        expectInvalid(validLink().replace(instanceId, "../etc/passwd"), PairingLinkError.INVALID_INSTANCE_ID)
        expectInvalid(validLink().replace(instanceId, "desk%201"), PairingLinkError.INVALID_INSTANCE_ID)
        expectInvalid(validLink().replace(instanceId, "a".repeat(129)), PairingLinkError.INVALID_INSTANCE_ID)
        expectInvalid(validLink().replace("pv=1.3.0", "pv=abc"), PairingLinkError.INVALID_PV)
        expectInvalid(validLink().replace("pv=1.3.0", "pv=1.3"), PairingLinkError.INVALID_PV)
        expectInvalid(validLink().replace("name=Studio-MacBook", "name=%ZZ"), PairingLinkError.MALFORMED)
        expectInvalid(validLink().replace("name=Studio-MacBook", "name=%2"), PairingLinkError.MALFORMED)
        expectInvalid(validLink().replace("name=Studio-MacBook", "name=%FF"), PairingLinkError.MALFORMED)
    }

    @Test
    fun `percent encoded non ASCII UTF-8 is accepted but raw non ASCII is rejected`() {
        val encoded = parse(validLink().replace("name=Studio-MacBook", "name=caf%C3%A9"))
        assertTrue(encoded is PairingLinkResult.Valid)
        assertEquals("café", (encoded as PairingLinkResult.Valid).link.name)
        expectInvalid(validLink().replace("name=Studio-MacBook", "name=café"), PairingLinkError.MALFORMED)
    }

    @Test
    fun `overly long link is rejected`() {
        expectInvalid(validLink() + "&extra=" + "a".repeat(2048), PairingLinkError.TOO_LONG)
    }

    @Test
    fun `name injection attempts and overly long names are rejected`() {
        val badNames = listOf(
            "<script>alert(1)</script>",
            "Studio%22onclick%3D%22x",
            "Studio%27%20OR%20%271%27%3D%271",
            "Studio%5CMacBook",
            "Studio%60whoami%60",
            "Studio{host}",
            "Studio%0AMacBook", // newline after percent-decoding
            "Studio%09MacBook", // tab after percent-decoding
            "Studio%E2%80%AEMacBook", // bidi override after percent-decoding
            "%20Studio",
            "Studio%20",
            "a".repeat(65),
            "",
            "%00",
        )
        for (name in badNames) {
            expectInvalid(
                validLink().replace("name=Studio-MacBook", "name=$name"),
                PairingLinkError.INVALID_NAME,
            )
        }
        // Raw whitespace or control characters anywhere in the URI are malformed.
        expectInvalid(validLink().replace("name=Studio-MacBook", "name=Studio MacBook"), PairingLinkError.MALFORMED)
        expectInvalid(validLink().replace("v=1&", "v=1\n&"), PairingLinkError.MALFORMED)
    }

    @Test
    fun `unsupported protocol version hint is detected without blocking compatible minor bumps`() {
        val future = parse(validLink().replace("pv=1.3.0", "pv=9.9.9"))
        assertTrue(future is PairingLinkResult.Valid)
        assertTrue((future as PairingLinkResult.Valid).link.isUnsupportedVersionHint())

        val older = parse(validLink().replace("pv=1.3.0", "pv=0.9.0"))
        assertTrue(older is PairingLinkResult.Valid)
        assertTrue((older as PairingLinkResult.Valid).link.isUnsupportedVersionHint())

        val minor = parse(validLink().replace("pv=1.3.0", "pv=1.3.0"))
        assertFalse((minor as PairingLinkResult.Valid).link.isUnsupportedVersionHint())
    }

    @Test
    fun `every error reason has a non empty message template and safe output`() {
        for (reason in PairingLinkError.entries) {
            val invalid = PairingLinkResult.Invalid(reason, listOf("arg1", "arg2"))
            val message = invalid.message { resId -> "template:$resId" }
            assertTrue("Missing template for $reason", message.isNotBlank())
            assertFalse(message.contains(code))
        }
    }
}
