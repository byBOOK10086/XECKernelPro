package me.weishu.kernelsu.ui.screen.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64

/**
 * S-2 回归：SPKI 根钉扎、challenge 比对、证书链验签。
 *
 * 夹具证书由测试外一次性生成的 P-256 链（根 DN 故意写成 `O=Google` 但公钥不是
 * Google 根），所以"DN 含 Google 就信"的旧逻辑会误判，新逻辑必须拒绝。
 * 另用随包 `xec_keybox.xml` 的真实 Google 根链验证 SPKI 钉扎与验签能通过。
 */
class TeeAttestationTest {

    private val challenge = ByteArray(32) { (it + 1).toByte() }

    // 2026-06-01T00:00:00Z，位于夹具证书 2020..2040 有效期内。
    private val nowMs = 1_780_000_000_000L

    @Test fun googleRootSpkiConstantsAreExactPinnedRoots() {
        val google = Base64.getDecoder().decode(TeeAttestation.GOOGLE_ROOT_SPKI)
        val rkp = Base64.getDecoder().decode(TeeAttestation.GOOGLE_RKP_ROOT_SPKI)
        assertEquals(550, google.size)
        assertEquals(120, rkp.size)
        assertEquals("feb2ea7551ee316ed4bb443c8293b884dbfdea40b603ee3e4f4a897e4580fbae", sha256Hex(google))
        assertEquals("3ee44512a1af2beb39c889490c60ea3f82e43f5d5a5532f5ab9419f676cd07ec", sha256Hex(rkp))
        assertEquals(TeeAttestation.ROOT_KIND_GOOGLE, TeeAttestation.rootKindForSpki(google))
        assertEquals(TeeAttestation.ROOT_KIND_GOOGLE_RKP, TeeAttestation.rootKindForSpki(rkp))
        assertEquals(TeeAttestation.ROOT_KIND_UNKNOWN, TeeAttestation.rootKindForSpki(ByteArray(550) { 1 }))
        assertEquals(TeeAttestation.ROOT_KIND_UNKNOWN, TeeAttestation.rootKindForSpki(ByteArray(0)))
    }

    @Test fun duplicatedSpkiConstantsMatchEngineRootPemFiles() {
        val googlePem = firstExisting(
            "../../third_party/tricky-addon-enhanced/rust/src/keybox/roots/google.pem",
            "../third_party/tricky-addon-enhanced/rust/src/keybox/roots/google.pem",
            "third_party/tricky-addon-enhanced/rust/src/keybox/roots/google.pem",
        )
        val rkpPem = firstExisting(
            "../../third_party/tricky-addon-enhanced/rust/src/keybox/roots/google_rkp.pem",
            "../third_party/tricky-addon-enhanced/rust/src/keybox/roots/google_rkp.pem",
            "third_party/tricky-addon-enhanced/rust/src/keybox/roots/google_rkp.pem",
        )
        assumeTrue("engine root PEM fixtures are not present in this checkout", googlePem != null && rkpPem != null)
        assertEquals(
            Base64.getDecoder().decode(TeeAttestation.GOOGLE_ROOT_SPKI).toList(),
            pemBody(googlePem!!.readText()).toList(),
        )
        assertEquals(
            Base64.getDecoder().decode(TeeAttestation.GOOGLE_RKP_ROOT_SPKI).toList(),
            pemBody(rkpPem!!.readText()).toList(),
        )
    }

    @Test fun googleDnWithNonGoogleKeyIsNotTrusted() {
        val chain = fixtureChain()
        assertTrue("fixture chain must be cryptographically valid", TeeAttestation.verifyChain(chain, nowMs))
        val result = TeeAttestation.parse(strongBox = false, chain = chain, expectedChallenge = challenge, nowMs = nowMs)
        assertTrue("fresh + valid signature chain should parse", result.ok)
        assertNull(result.error)
        assertTrue(result.challengeMatched)
        assertTrue(result.chainVerified)
        // 根 DN 是 "CN=Google Hardware Attestation Root,O=Google"，但公钥不是 Google 根。
        assertFalse(result.rootSpkiMatched)
        assertFalse(result.googleRoot)
        assertEquals(TeeAttestation.Level.TEE, result.securityLevel)
        assertEquals(TeeAttestation.Level.TEE, result.keymasterLevel)
        assertEquals(TeeAttestation.BootState.VERIFIED, result.verifiedBootState)
        assertEquals(true, result.deviceLocked)
        assertEquals(35, result.osVersion)
        assertEquals(202612, result.osPatchLevel)
        assertEquals(3, result.chainSize)
        assertEquals(3, result.chainSubjects.size)
    }

    @Test fun challengeMismatchRejectsTheProof() {
        val chain = fixtureChain()
        val wrong = ByteArray(32) { 0x7F }
        val result = TeeAttestation.parse(strongBox = false, chain = chain, expectedChallenge = wrong, nowMs = nowMs)
        assertFalse(result.ok)
        assertFalse(result.challengeMatched)
        assertTrue(result.chainVerified)
        assertNotNull(result.error)
        assertTrue(result.error!!.contains("challenge"))
    }

    @Test fun brokenChainSignatureIsRejected() {
        val root = cert(ROOT)
        val inter = cert(INTER)
        val leafBad = cert(LEAF_BAD)
        val chain = listOf(leafBad, inter, root)
        assertFalse("leaf signed by another key with the same issuer DN must fail", TeeAttestation.verifyChain(chain, nowMs))
        val result = TeeAttestation.parse(false, chain, challenge, nowMs)
        assertFalse(result.ok)
        assertFalse(result.chainVerified)
        assertNotNull(result.error)
        assertTrue(result.error!!.contains("证书链"))

        // issuer/subject 不连续同样失败。
        val leaf = cert(LEAF)
        assertFalse(TeeAttestation.verifyChain(listOf(leaf, root, inter), nowMs))
        // 少于 2 张证书失败。
        assertFalse(TeeAttestation.verifyChain(listOf(leaf), nowMs))
        assertFalse(TeeAttestation.verifyChain(emptyList(), nowMs))
    }

    @Test fun expiredChainIsRejected() {
        val chain = fixtureChain()
        val farFuture = 2_300_000_000_000L // 2042-11，夹具 notAfter=2040-01-01
        assertFalse(TeeAttestation.verifyChain(chain, farFuture))
        val result = TeeAttestation.parse(false, chain, challenge, farFuture)
        assertFalse(result.ok)
        assertFalse(result.chainVerified)
    }

    @Test fun bundledKeyboxChainVerifiesAndPinsToGoogleSpki() {
        val chain = bundledKeyboxChain()
        assertEquals(3, chain.size)
        assertTrue("bundled keybox chain must verify", TeeAttestation.verifyChain(chain, nowMs))
        assertEquals(TeeAttestation.ROOT_KIND_GOOGLE, TeeAttestation.rootKindForSpki(chain.last().publicKey.encoded))
        assertEquals(TeeAttestation.ROOT_KIND_UNKNOWN, TeeAttestation.rootKindForSpki(chain.first().publicKey.encoded))
        // keybox 证书本身不是 KeyDescription 证明证书：链/根可以过，但 desc 缺失必须 ok=false。
        val result = TeeAttestation.parse(false, chain, challenge, nowMs)
        assertFalse(result.ok)
        assertTrue(result.chainVerified)
        assertTrue(result.rootSpkiMatched)
        assertTrue(result.googleRoot)
        assertFalse(result.challengeMatched)
        assertNotNull(result.error)
        assertEquals(3, result.chainSize)
    }

    @Test fun emptyChainFailsClosed() {
        val result = TeeAttestation.parse(false, emptyList(), challenge, nowMs)
        assertFalse(result.ok)
        assertFalse(result.challengeMatched)
        assertFalse(result.rootSpkiMatched)
        assertFalse(result.chainVerified)
        assertFalse(result.googleRoot)
        assertNotNull(result.error)
        assertEquals(0, result.chainSize)
    }

    // ------------------------------------------------------------------ fixtures / helpers

    private fun fixtureChain(): List<X509Certificate> = listOf(cert(LEAF), cert(INTER), cert(ROOT))

    private fun cert(base64Der: String): X509Certificate =
        CertificateFactory.getInstance("X.509").generateCertificate(
            Base64.getDecoder().decode(base64Der).inputStream(),
        ) as X509Certificate

    private fun bundledKeyboxChain(): List<X509Certificate> {
        val file = firstExisting(
            "src/main/assets/xec_keybox.xml",
            "app/src/main/assets/xec_keybox.xml",
            "manager/app/src/main/assets/xec_keybox.xml",
        ) ?: error("xec_keybox.xml fixture not found from ${File(".").absolutePath}")
        val blocks = Regex("-----BEGIN CERTIFICATE-----(.*?)-----END CERTIFICATE-----", RegexOption.DOT_MATCHES_ALL)
            .findAll(file.readText())
            .map { it.groupValues[1] }
            .take(3)
            .toList()
        assertEquals(3, blocks.size)
        val factory = CertificateFactory.getInstance("X.509")
        return blocks.map { body ->
            factory.generateCertificate(
                ("-----BEGIN CERTIFICATE-----\n" + body.trim() + "\n-----END CERTIFICATE-----\n").byteInputStream(),
            ) as X509Certificate
        }
    }

    private fun firstExisting(vararg paths: String): File? = paths.map(::File).firstOrNull { it.isFile }

    private fun pemBody(text: String): ByteArray {
        val body = text.substringAfter("-----BEGIN PUBLIC KEY-----").substringBefore("-----END PUBLIC KEY-----")
        return Base64.getDecoder().decode(body.filterNot { it.isWhitespace() })
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        // 夹具生成说明：EC P-256；有效期 2020-01-01..2040-01-01。
        // ROOT 的 Subject/Issuer 故意写 "CN=Google Hardware Attestation Root,O=Google,C=US"，
        // 但密钥是测试随机生成的（不是 Google 根），用来验证 DN 不再参与信任判断。
        // INTER/ROGUE 同 Subject DN、不同密钥；LEAF 由 INTER 签发，LEAF_BAD 由 ROGUE 签发，
        // 两者都带同一份 KeyDescription 扩展（challenge = 01..20，TEE，locked/verified）。
        const val ROOT =
            "MIIBtzCCAV2gAwIBAgIUAirW6ONOx4c+1bX7ASopmRwqwHkwCgYIKoZIzj0EAwIwSTELMAkGA1UEBhMCVVMxDzANBgNVBAoMBkdvb2dsZTEpMCcGA1UEAwwgR29vZ2xlIEhhcmR3YXJlIEF0dGVzdGF0aW9uIFJvb3QwHhcNMjAwMTAxMDAwMDAwWhcNNDAwMTAxMDAwMDAwWjBJMQswCQYDVQQGEwJVUzEPMA0GA1UECgwGR29vZ2xlMSkwJwYDVQQDDCBHb29nbGUgSGFyZHdhcmUgQXR0ZXN0YXRpb24gUm9vdDBZMBMGByqGSM49AgEGCCqGSM49AwEHA0IABAq5cxGHOU6TS4eS6furhw9Ce7lXxHnPROgNyM4GDnOAOHKQ6QSa2wXY6TjYI9ECxT3JV+tIdUw8V7bY7OgZ4gGjIzAhMA8GA1UdEwEB/wQFMAMBAf8wDgYDVR0PAQH/BAQDAgGGMAoGCCqGSM49BAMCA0gAMEUCIQDCtV17+EoniA8/L1vJvtgB4/WV0N0QjDFq/lpV984OSAIgMAW1NhLL0Zqm8V4+X7agMdaNcid5zHJlzlJHQIefihU="
        const val INTER =
            "MIIBqTCCAU6gAwIBAgIUTZnCpMam79hxfkihm+wvSMaKjjIwCgYIKoZIzj0EAwIwSTELMAkGA1UEBhMCVVMxDzANBgNVBAoMBkdvb2dsZTEpMCcGA1UEAwwgR29vZ2xlIEhhcmR3YXJlIEF0dGVzdGF0aW9uIFJvb3QwHhcNMjAwMTAxMDAwMDAwWhcNNDAwMTAxMDAwMDAwWjA6MQswCQYDVQQGEwJVUzEPMA0GA1UECgwGR29vZ2xlMRowGAYDVQQDDBFUZXN0IEludGVybWVkaWF0ZTBZMBMGByqGSM49AgEGCCqGSM49AwEHA0IABPbLvxgXH7UL6QozXap2yixbwkCdpcv2CTwMBJFPFLLPXvdabgH2oLC4B0nRinijotwnGzftsHF9kENw49R5xzCjIzAhMA8GA1UdEwEB/wQFMAMBAf8wDgYDVR0PAQH/BAQDAgGGMAoGCCqGSM49BAMCA0kAMEYCIQD8WE6WKijGKBhSJ7b+57tkVNF1TDSf5N06oWdcCMVwAgIhALgDW5WbZcVdj7dPnEGwIRRPpM853PoFOd/7Z7zHmfcM"
        const val ROGUE =
            "MIIBqDCCAU6gAwIBAgIUEH+fmo69rnk5VawaK9TTeAN9zn8wCgYIKoZIzj0EAwIwSTELMAkGA1UEBhMCVVMxDzANBgNVBAoMBkdvb2dsZTEpMCcGA1UEAwwgR29vZ2xlIEhhcmR3YXJlIEF0dGVzdGF0aW9uIFJvb3QwHhcNMjAwMTAxMDAwMDAwWhcNNDAwMTAxMDAwMDAwWjA6MQswCQYDVQQGEwJVUzEPMA0GA1UECgwGR29vZ2xlMRowGAYDVQQDDBFUZXN0IEludGVybWVkaWF0ZTBZMBMGByqGSM49AgEGCCqGSM49AwEHA0IABCjuzKiDlAwMSSCa4/LeuskUDqu1hV6iSp8JS1xutbJpPyPNfnLWHF13IbNTmwWNsNyaGf8QoqD5DoNVVAg2tvCjIzAhMA8GA1UdEwEB/wQFMAMBAf8wDgYDVR0PAQH/BAQDAgGGMAoGCCqGSM49BAMCA0gAMEUCIQCtzxaIffX8tCq8mC9W6JWMk3e6G11rLKV58eajtT486gIgWRmel8MlV0bZ/2dyI+m+CiOwnKR9KhTR2Rxg6Phty2c="
        const val LEAF =
            "MIICNjCCAdugAwIBAgIUNi9WWzbqSnngJuDgiLu/OuJ7rFIwCgYIKoZIzj0EAwIwOjELMAkGA1UEBhMCVVMxDzANBgNVBAoMBkdvb2dsZTEaMBgGA1UEAwwRVGVzdCBJbnRlcm1lZGlhdGUwHhcNMjAwMTAxMDAwMDAwWhcNNDAwMTAxMDAwMDAwWjAsMQswCQYDVQQGEwJVUzEPMA0GA1UECgwGR29vZ2xlMQwwCgYDVQQDDANURUUwWTATBgcqhkjOPQIBBggqhkjOPQMBBwNCAATUYYjMko2d2ufY3dyJ8xxv0gAfneZ0tnrfjENMNZIgygvi3pVEBxjuMZWNIGSsA7G/NTXQqS0koP4TaJfUrNnqo4HMMIHJMAwGA1UdEwEB/wQCMAAwDgYDVR0PAQH/BAQDAgeAMIGoBgorBgEEAdZ5AgERBIGZMIGWAgIB9AoBAQICAfQKAQEEIAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8gBAAwADBgv4VATDBKBCAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAEB/woBAAQg7u7u7u7u7u7u7u7u7u7u7u7u7u7u7u7u7u7u7u7u7u6/hUEDAgEjv4VCBQIDAxd0MAoGCCqGSM49BAMCA0kAMEYCIQCkmWQFvxBaXj2RDdHHPLzUGiervdqtnKQVELspXiauAgIhAL4JNurWerD6MNT7nXd13s4pyIzZIDOFQWDhiIXlPLCY"
        const val LEAF_BAD =
            "MIICNjCCAdugAwIBAgIUEly46O0dgG+XYjh31DnsN3TDvG8wCgYIKoZIzj0EAwIwOjELMAkGA1UEBhMCVVMxDzANBgNVBAoMBkdvb2dsZTEaMBgGA1UEAwwRVGVzdCBJbnRlcm1lZGlhdGUwHhcNMjAwMTAxMDAwMDAwWhcNNDAwMTAxMDAwMDAwWjAsMQswCQYDVQQGEwJVUzEPMA0GA1UECgwGR29vZ2xlMQwwCgYDVQQDDANURUUwWTATBgcqhkjOPQIBBggqhkjOPQMBBwNCAAQ+cjAveMGUMlHfDRNzM3nugjPTZ34r8YYwkxhKiJlZQubWvmGIwFco6L8jnJ+9AHt9wDIRpJahbhKomwOlty8Lo4HMMIHJMAwGA1UdEwEB/wQCMAAwDgYDVR0PAQH/BAQDAgeAMIGoBgorBgEEAdZ5AgERBIGZMIGWAgIB9AoBAQICAfQKAQEEIAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8gBAAwADBgv4VATDBKBCAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAEB/woBAAQg7u7u7u7u7u7u7u7u7u7u7u7u7u7u7u7u7u7u7u7u7u6/hUEDAgEjv4VCBQIDAxd0MAoGCCqGSM49BAMCA0kAMEYCIQC/1JodlCl5CTiRUpL/eAHg275dmrhijeYZSpfmfvQISgIhAJzJ8xsAChkVZsg9+7HOPvhm3uMSrz6WYojffSC3jSn1"
    }
}
