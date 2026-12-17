package me.weishu.kernelsu.ui.screen.settings

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * S-2: KeyDescription 的 challenge / securityLevel / RootOfTrust 解析回归。
 *
 * DER 夹具按 AOSP `KeyCreationResult.aidl` 的 KeyDescription schema 手工构造：
 *  - attestationChallenge 是第 5 个字段（索引 4），不是索引 2（索引 2 是 keyMintVersion）；
 *  - [704] RootOfTrust 是 EXPLICIT 包装的 SEQUENCE，内部字段是普通 BOOLEAN/ENUMERATED；
 *  - [705]/[706] 是 EXPLICIT INTEGER，内容里还有一层 INTEGER TLV。
 */
class KeyDescriptionTest {

    private val challenge = ByteArray(32) { (it + 1).toByte() }

    @Test fun parsesChallengeSecurityLevelsAndRootOfTrustFromRealEncoding() {
        val parsed = KeyDescription.parse(keyDescription(challenge))
        assertNotNull(parsed)
        val p = parsed!!
        assertEquals(KeyDescription.Level.TEE, p.securityLevel)
        assertEquals(KeyDescription.Level.TEE, p.keymasterLevel)
        assertEquals(KeyDescription.BootState.VERIFIED, p.verifiedBootState)
        assertEquals(true, p.deviceLocked)
        assertEquals(35, p.osVersion)
        assertEquals(202612, p.osPatchLevel)
        assertArrayEquals(challenge, p.challenge)
    }

    @Test fun parsesSoftwareSecurityLevel() {
        val parsed = KeyDescription.parse(keyDescription(challenge, securityLevel = KeyDescription.Level.SOFTWARE))
        assertNotNull(parsed)
        assertEquals(KeyDescription.Level.SOFTWARE, parsed!!.securityLevel)
        assertEquals(KeyDescription.Level.SOFTWARE, parsed.keymasterLevel)
    }

    @Test fun missingOrNonOctetStringChallengeIsNullInsteadOfGuessed() {
        val missing = KeyDescription.parse(keyDescription(challenge, challengeField = integer(0)))
        assertNotNull(missing)
        assertNull(missing!!.challenge)
        // 其它字段仍然按原行为解析。
        assertEquals(KeyDescription.Level.TEE, missing.securityLevel)
        assertEquals(KeyDescription.BootState.VERIFIED, missing.verifiedBootState)

        val empty = KeyDescription.parse(keyDescription(ByteArray(0)))
        assertNotNull(empty)
        assertEquals(0, empty!!.challenge?.size)
    }

    @Test fun challengeComparisonRejectsMismatchMissingAndEmpty() {
        val parsed = KeyDescription.parse(keyDescription(challenge))!!
        assertTrue(TeeAttestation.challengeMatches(challenge, parsed.challenge))
        assertFalse(TeeAttestation.challengeMatches(ByteArray(32) { 0x7F }, parsed.challenge))
        assertFalse(TeeAttestation.challengeMatches(challenge, null))
        assertFalse(TeeAttestation.challengeMatches(challenge, ByteArray(0)))
        assertFalse(TeeAttestation.challengeMatches(ByteArray(0), ByteArray(0)))
        // 前缀相同、长度不同也不能通过（防止截断/补零绕过）。
        assertFalse(TeeAttestation.challengeMatches(challenge, challenge.copyOf(31)))
        assertFalse(TeeAttestation.challengeMatches(challenge, challenge + byteArrayOf(0)))
    }

    @Test fun unwrapOctetStringStripsExtensionWrapper() {
        val keyDescription = keyDescription(challenge)
        val extensionValue = octets(keyDescription)
        assertArrayEquals(keyDescription, KeyDescription.unwrapOctetString(extensionValue))
        assertNull(KeyDescription.unwrapOctetString(byteArrayOf(0x02, 0x01, 0x01)))
        assertNull(KeyDescription.unwrapOctetString(ByteArray(0)))
    }

    @Test fun explicitRootOfTrustFieldsAreNotMisreadAsContextTags() {
        // 确认我们按真实编码（普通 BOOLEAN / ENUMERATED）解析，而不是旧代码假设的 [0]/[1]。
        val parsed = KeyDescription.parse(
            keyDescription(
                challenge,
                bootState = KeyDescription.BootState.UNVERIFIED,
                deviceLocked = false,
                osVersion = 34,
                osPatchLevel = 202501,
            ),
        )
        assertNotNull(parsed)
        val p = parsed!!
        assertEquals(KeyDescription.BootState.UNVERIFIED, p.verifiedBootState)
        assertEquals(false, p.deviceLocked)
        assertEquals(34, p.osVersion)
        assertEquals(202501, p.osPatchLevel)
    }

    @Test fun malformedDerReturnsNullInsteadOfPartialGarbage() {
        assertNull(KeyDescription.parse(ByteArray(0)))
        assertNull(KeyDescription.parse(byteArrayOf(0x30, 0x05, 0x02, 0x01)))
    }

    @Test fun parsesOhMyKeymintReferenceEncoding() {
        // 来自 third_party/OhMyKeymint/src/ta/src/cert.rs::test_attest_ext_encode_decode
        // 的权威编码：TEE=1、challenge="abc"、uniqueId="xxx"、RootOfTrust 为
        // [704] EXPLICIT SEQUENCE（locked=false、bootState=2）。
        val der = hex(
            "3071" + "0202012c" + "0a0101" + "0202012c" + "0a0101" + "0403616263" + "0403787878" +
                "3000" + "3055" + "a203020103" + "bf85404c304a0420" + "bb".repeat(32) +
                "010100" + "0a0102" + "0420" + "ee".repeat(32),
        )
        val parsed = KeyDescription.parse(der)
        assertNotNull(parsed)
        val p = parsed!!
        assertEquals(KeyDescription.Level.TEE, p.securityLevel)
        assertEquals(KeyDescription.Level.TEE, p.keymasterLevel)
        assertArrayEquals("abc".toByteArray(), p.challenge)
        assertEquals(KeyDescription.BootState.UNVERIFIED, p.verifiedBootState)
        assertEquals(false, p.deviceLocked)
        assertNull(p.osVersion)
        assertNull(p.osPatchLevel)
    }

    private fun hex(text: String): ByteArray =
        text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    // ------------------------------------------------------------------ DER fixture builders

    private fun keyDescription(
        challenge: ByteArray,
        securityLevel: Int = KeyDescription.Level.TEE,
        bootState: Int = KeyDescription.BootState.VERIFIED,
        deviceLocked: Boolean = true,
        osVersion: Int = 35,
        osPatchLevel: Int = 202612,
        challengeField: ByteArray = octets(challenge),
    ): ByteArray {
        val rootOfTrust = seq(
            octets(ByteArray(32)), // verifiedBootKey
            boolean(deviceLocked),
            enumerated(bootState),
            octets(ByteArray(32) { 0xEE.toByte() }), // verifiedBootHash
        )
        val softwareEnforced = seq()
        val hardwareEnforced = seq(
            contextExplicit(704, rootOfTrust),
            contextExplicit(705, integer(osVersion)),
            contextExplicit(706, integer(osPatchLevel)),
        )
        return seq(
            integer(500), // attestationVersion
            enumerated(securityLevel), // attestationSecurityLevel
            integer(500), // keyMintVersion
            enumerated(securityLevel), // keyMintSecurityLevel
            challengeField, // attestationChallenge (index 4)
            octets(ByteArray(0)), // uniqueId (index 5)
            softwareEnforced, // index 6
            hardwareEnforced, // index 7
        )
    }

    private fun tlv(firstByte: Int, tagNumber: Int, value: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        if (tagNumber < 0x1F) {
            out.write(firstByte or tagNumber)
        } else {
            out.write(firstByte or 0x1F)
            val tagBytes = ArrayList<Int>()
            var t = tagNumber
            tagBytes += t and 0x7F
            t = t shr 7
            while (t > 0) {
                tagBytes += (t and 0x7F) or 0x80
                t = t shr 7
            }
            for (i in tagBytes.indices.reversed()) out.write(tagBytes[i])
        }
        val len = value.size
        if (len < 0x80) {
            out.write(len)
        } else {
            val lenBytes = ArrayList<Int>()
            var l = len
            while (l > 0) {
                lenBytes += l and 0xFF
                l = l shr 8
            }
            out.write(0x80 or lenBytes.size)
            for (i in lenBytes.indices.reversed()) out.write(lenBytes[i])
        }
        out.write(value)
        return out.toByteArray()
    }

    private fun seq(vararg parts: ByteArray): ByteArray {
        var body = ByteArray(0)
        for (part in parts) body += part
        return tlv(0x30, 0, body)
    }

    private fun octets(value: ByteArray): ByteArray = tlv(0x04, 0, value)

    private fun boolean(value: Boolean): ByteArray = tlv(0x01, 0, byteArrayOf(if (value) 0xFF.toByte() else 0))

    private fun enumerated(value: Int): ByteArray = tlv(0x0A, 0, byteArrayOf(value.toByte()))

    private fun integer(value: Int): ByteArray = tlv(0x02, 0, intBytes(value))

    private fun contextExplicit(tagNumber: Int, inner: ByteArray): ByteArray = tlv(0xA0, tagNumber, inner)

    private fun intBytes(value: Int): ByteArray {
        require(value >= 0)
        if (value == 0) return byteArrayOf(0)
        val out = ArrayList<Byte>()
        var x = value
        while (x > 0) {
            out += (x and 0xFF).toByte()
            x = x shr 8
        }
        if (out.last().toInt() and 0x80 != 0) out += 0
        return out.reversed().toByteArray()
    }
}
