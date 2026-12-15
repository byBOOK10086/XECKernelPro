package me.weishu.kernelsu.ui.screen.tools

import android.util.Base64
import android.app.Application
import java.io.File
import java.security.KeyFactory
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 密钥签发页“请求失败”回归：写入两条链路（carrier 需 PKCS#8 EC-only，OMK 需
 * SEC1 EC-only）的格式转换与失败码必须稳定。
 *
 * 用真实随包/仓库里的箱子做夹具：不复制额外的私钥材料到测试目录。
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class KeyboxPoolRepositoryTest {

    private fun bundledKeybox(): ByteArray =
        RuntimeEnvironment.getApplication().assets.open("xec_keybox.xml").use { it.readBytes() }

    /** 仓库里随包的 OMK 专用箱（EC-only，SEC1 私钥）。 */
    private fun omkFixture(): File? {
        val local = listOf(
            File("../../userspace/ksud/builtin/tricky_store/keybox-omk.xml"),
            File("userspace/ksud/builtin/tricky_store/keybox-omk.xml"),
        )
        return local.firstOrNull { it.isFile }
    }

    private fun certOf(xml: String): X509Certificate {
        val body = Regex("-----BEGIN CERTIFICATE-----(.*?)-----END CERTIFICATE-----", RegexOption.DOT_MATCHES_ALL)
            .find(xml)!!.groupValues[1]
        val pem = "-----BEGIN CERTIFICATE-----\n" + body.trim().lines().joinToString("\n") { it.trim() } +
            "\n-----END CERTIFICATE-----\n"
        return CertificateFactory.getInstance("X.509").generateCertificate(pem.byteInputStream()) as X509Certificate
    }

    private fun privateKeyDerOf(xml: String): ByteArray {
        val block = Regex("-----BEGIN PRIVATE KEY-----(.*?)-----END PRIVATE KEY-----", RegexOption.DOT_MATCHES_ALL)
            .find(xml)
        assertNotNull("expected a PKCS#8 private key block", block)
        val body = block!!.groupValues[1].filterNot { it.isWhitespace() }
        return Base64.decode(body, Base64.DEFAULT)
    }

    /** 私钥能对固定挑战签名、叶证书公钥能验签，说明配对没被格式转换破坏。 */
    private fun assertKeyMatchesLeaf(xml: String) {
        val cert = certOf(xml)
        val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(privateKeyDerOf(xml)))
        val challenge = "KernelSU keybox pool key match".toByteArray(Charsets.US_ASCII)
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(key)
            update(challenge)
            sign()
        }
        val verified = Signature.getInstance("SHA256withECDSA").run {
            initVerify(cert.publicKey)
            update(challenge)
            verify(signature)
        }
        assertTrue("converted private key must match the leaf certificate", verified)
    }

    @Test
    fun bundledDualKeyBoxBecomesEcOnlyPkcs8() {
        val ecOnly = KeyboxPoolRepository.ecOnlyXml(bundledKeybox())
        assertNotNull(ecOnly)
        val text = ecOnly!!.toString(Charsets.UTF_8)
        assertFalse("RSA key must be stripped", text.contains("algorithm=\"rsa\""))
        assertEquals("exactly one EC key expected", 1, Regex("<Key\\s").findAll(text).count())
        assertTrue(text.contains("BEGIN PRIVATE KEY"))
        assertFalse(text.contains("BEGIN EC PRIVATE KEY"))
        assertKeyMatchesLeaf(text)
    }

    @Test
    fun sec1PrivateKeyBecomesPkcs8WithoutInlineCurveParameters() {
        val fixture = omkFixture()
        assumeTrue("repository keybox-omk.xml fixture not found", fixture != null)
        val ecOnly = KeyboxPoolRepository.ecOnlyXml(fixture!!.readBytes())
        assertNotNull(ecOnly)
        val text = ecOnly!!.toString(Charsets.UTF_8)
        assertTrue(text.contains("BEGIN PRIVATE KEY"))
        assertFalse("SEC1 block should be rewritten as PKCS#8", text.contains("BEGIN EC PRIVATE KEY"))
        assertKeyMatchesLeaf(text)
        // OMK 1.3.0 不接受 PKCS#8 里内嵌的 named-curve 参数（A0 0A 06 08 2A 86 48 CE 3D 03 01 07）。
        val innerMarker = byteArrayOf(
            0xA0.toByte(), 0x0A, 0x06, 0x08, 0x2A, 0x86.toByte(), 0x48,
            0xCE.toByte(), 0x3D, 0x03, 0x01, 0x07,
        )
        val der = privateKeyDerOf(text)
        val containsMarker = der.indices.any { i ->
            i + innerMarker.size <= der.size && innerMarker.indices.all { der[i + it] == innerMarker[it] }
        }
        assertFalse("inline curve parameters must be stripped", containsMarker)
    }

    @Test
    fun omkCopyKeepsSec1AndDropsRsa() {
        val fixture = omkFixture()
        assumeTrue("repository keybox-omk.xml fixture not found", fixture != null)
        val raw = fixture!!.readBytes()
        // 只有 EC、没有 RSA 的箱子必须原样保留（含 SEC1 私钥格式）。
        assertArrayEquals(raw, KeyboxPoolRepository.ecOnlySec1Xml(raw))

        val stripped = KeyboxPoolRepository.ecOnlySec1Xml(bundledKeybox())
        assertNotNull(stripped)
        val text = stripped!!.toString(Charsets.UTF_8)
        assertFalse(text.contains("algorithm=\"rsa\""))
        assertEquals(1, Regex("<Key\\s").findAll(text).count())
    }

    @Test
    fun taResolutionCoversEveryKnownInstallLocation() {
        val command = KeyboxPoolRepository.taResolveCommand()
        KeyboxPoolRepository.TA_ENHANCED_CANDIDATES.forEach { path ->
            assertTrue("missing candidate $path", command.contains("'$path'"))
        }
        assertTrue(command.contains("[ -x "))
        assertTrue(command.contains("printf"))
        // 候选顺序与 engineconf.sh 的 _ta_enhanced_bin() 一致：先 staged 副本。
        assertEquals("/data/adb/.xudc_secure/ta-enhanced/bin/ta-enhanced", KeyboxPoolRepository.TA_ENHANCED_CANDIDATES.first())
    }

    @Test
    fun expiredCandidateFailsBeforeTouchingShell() {
        val candidate = KeyboxPoolRepository.Candidate(
            id = "expired",
            source = "test",
            sourceUrl = "asset://test",
            fetchedAt = 0L,
            sourceModifiedAt = null,
            validFrom = 1L,
            expiresAt = 2L,
            keyCount = 1,
            xml = ByteArray(0),
        )
        val failure = runBlocking {
            KeyboxPoolRepository.applyDetailed(RuntimeEnvironment.getApplication(), candidate)
        }
        assertEquals("stale-candidate", failure)
    }
}
