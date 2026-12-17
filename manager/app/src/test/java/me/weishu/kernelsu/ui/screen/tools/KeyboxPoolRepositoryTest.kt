package me.weishu.kernelsu.ui.screen.tools

import android.util.Base64
import android.app.Application
import java.io.File
import java.security.KeyFactory
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.weishu.kernelsu.ui.util.KeyboxGate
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

    private fun ecPrivateKeyDerOf(xml: String): ByteArray {
        val block = Regex("-----BEGIN EC PRIVATE KEY-----(.*?)-----END EC PRIVATE KEY-----", RegexOption.DOT_MATCHES_ALL)
            .find(xml)
        assertNotNull("expected an SEC1 EC private key block", block)
        val body = block!!.groupValues[1].filterNot { it.isWhitespace() }
        return Base64.decode(body, Base64.DEFAULT)
    }

    private val curveMarker = byteArrayOf(
        0xA0.toByte(), 0x0A, 0x06, 0x08, 0x2A, 0x86.toByte(), 0x48,
        0xCE.toByte(), 0x3D, 0x03, 0x01, 0x07,
    )

    private fun containsCurveMarker(der: ByteArray): Boolean = der.indices.any { i ->
        i + curveMarker.size <= der.size && curveMarker.indices.all { der[i + it] == curveMarker[it] }
    }

    private fun derBodyOffset(der: ByteArray): Int {
        val first = der[1].toInt() and 0xFF
        return 2 + if (first < 128) 0 else (first and 0x7F)
    }

    private fun derEndOffset(der: ByteArray, offset: Int): Int {
        val first = der[offset + 1].toInt() and 0xFF
        val body = offset + 2 + if (first < 128) 0 else (first and 0x7F)
        var length = first
        if (first >= 128) {
            length = 0
            for (i in offset + 2 until body) length = (length shl 8) or (der[i].toInt() and 0xFF)
        }
        return body + length
    }

    private fun tlv(tag: Int, body: ByteArray): ByteArray {
        val out = ArrayList<Byte>()
        out.add(tag.toByte())
        if (body.size < 128) {
            out.add(body.size.toByte())
        } else {
            val octets = ArrayList<Byte>()
            var length = body.size
            while (length > 0) {
                octets.add(0, (length and 0xFF).toByte())
                length = length ushr 8
            }
            out.add((0x80 or octets.size).toByte())
            out.addAll(octets)
        }
        body.forEach { out.add(it) }
        return out.toByteArray()
    }

    /** SEC1 去掉 `[0] parameters` 后剩下的内容（version + privateKey 等）。 */
    private fun sec1KeyPrefix(sec1: ByteArray): ByteArray {
        val body = derBodyOffset(sec1)
        val keyEnd = derEndOffset(sec1, derEndOffset(sec1, body))
        return sec1.copyOfRange(body, keyEnd)
    }

    private fun stripCurveParameters(sec1: ByteArray): ByteArray {
        val body = sec1.copyOfRange(derBodyOffset(sec1), derEndOffset(sec1, 0))
        val index = body.indices.firstOrNull { i ->
            i + curveMarker.size <= body.size && curveMarker.indices.all { body[i + it] == curveMarker[it] }
        }
        assertNotNull("fixture must carry named-curve parameters", index)
        val cleaned = body.copyOfRange(0, index!!) + body.copyOfRange(index + curveMarker.size, body.size)
        return tlv(0x30, cleaned)
    }

    private fun ecPem(der: ByteArray): String =
        "-----BEGIN EC PRIVATE KEY-----\n" +
            Base64.encodeToString(der, Base64.NO_WRAP).chunked(64).joinToString("\n") +
            "\n-----END EC PRIVATE KEY-----"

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
        assertTrue("bundled PKCS#8 must be converted for OMK", text.contains("BEGIN EC PRIVATE KEY"))
        assertFalse(text.contains("BEGIN PRIVATE KEY"))
    }

    @Test
    fun bundledPkcs8BecomesOmkSec1WithCurveParameters() {
        val rawXml = bundledKeybox().toString(Charsets.UTF_8)
        val originalPkcs8 = privateKeyDerOf(rawXml)
        val sec1Xml = KeyboxPoolRepository.ecOnlySec1Xml(bundledKeybox())
        assertNotNull(sec1Xml)
        val text = sec1Xml!!.toString(Charsets.UTF_8)
        val sec1 = ecPrivateKeyDerOf(text)
        assertTrue("OMK requires SEC1 [0] named-curve parameters", containsCurveMarker(sec1))
        // 私钥材料必须逐字节保留（version + privateKey 两段）。
        val inner = pkcs8InnerPrivateKey(originalPkcs8)
        assertArrayEquals(sec1KeyPrefix(inner), sec1KeyPrefix(sec1))
    }

    @Test
    fun sec1WithoutCurveParametersGetsThemRestored() {
        val fixture = omkFixture()
        assumeTrue("repository keybox-omk.xml fixture not found", fixture != null)
        val originalXml = fixture!!.readText(Charsets.UTF_8)
        val originalSec1 = ecPrivateKeyDerOf(originalXml)
        assertTrue(containsCurveMarker(originalSec1))
        val noParams = ecPem(stripCurveParameters(originalSec1))
        val strippedXml = originalXml.replace(
            Regex("(?s)-----BEGIN EC PRIVATE KEY-----.*?-----END EC PRIVATE KEY-----"),
            noParams,
        )
        val out = KeyboxPoolRepository.ecOnlySec1Xml(strippedXml.toByteArray(Charsets.UTF_8))
        assertNotNull(out)
        val restored = ecPrivateKeyDerOf(out!!.toString(Charsets.UTF_8))
        assertArrayEquals("missing SEC1 parameters must be restored from the leaf certificate", originalSec1, restored)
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

    @Test
    fun blockedBootGateFailsBeforeAnyWrite() {
        val now = System.currentTimeMillis()
        val candidate = KeyboxPoolRepository.Candidate(
            id = "blocked",
            source = "test",
            sourceUrl = "asset://test",
            fetchedAt = now,
            sourceModifiedAt = null,
            validFrom = now - 1_000L,
            expiresAt = now + 86_400_000L,
            keyCount = 1,
            xml = ByteArray(0),
        )
        val app = RuntimeEnvironment.getApplication()
        listOf(
            KeyboxGate.Evaluation(KeyboxGate.Verdict.BLOCKED_TRUE_LOCKED) to "gate:locked",
            KeyboxGate.Evaluation(KeyboxGate.Verdict.BLOCKED_SPOOF) to "gate:spoof",
            KeyboxGate.Evaluation(KeyboxGate.Verdict.UNKNOWN, noRoot = true) to "gate:no-root",
            KeyboxGate.Evaluation(KeyboxGate.Verdict.UNKNOWN) to "gate:unknown",
        ).forEach { (evaluation, expected) ->
            val failure = runBlocking {
                KeyboxPoolRepository.applyDetailed(app, candidate) { evaluation }
            }
            assertEquals(expected, failure)
        }
        // 闸门探测本身抛异常也必须失败关闭，且不落到普通写入失败。
        val thrown = runBlocking {
            KeyboxPoolRepository.applyDetailed(app, candidate) { error("gate probe exploded") }
        }
        assertEquals("gate:unknown", thrown)
    }

    @Test
    fun applyLockSerializesConcurrentTransactions() = runBlocking {
        // R-11: 自动/手动/WebUI 共享同一把对象锁；并发进入时事务必须串行执行，
        // 否则 carrier 与 OMK 可能来自不同箱子。
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        val order = Collections.synchronizedList(mutableListOf<Int>())
        val jobs = (1..3).map { index ->
            launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                KeyboxPoolRepository.withApplyLock {
                    val current = active.incrementAndGet()
                    maxActive.updateAndGet { maxOf(it, current) }
                    order += index
                    delay(40)
                    active.decrementAndGet()
                }
            }
        }
        jobs.forEach { it.join() }
        assertEquals(1, maxActive.get())
        assertEquals(listOf(1, 2, 3), order.toList())
    }

    @Test
    fun applyDetailedSerializesGateCheckAndTransaction() = runBlocking {
        // R-11 + R-06：applyDetailed 必须先拿对象锁再查 gate / 进入写入事务，
        // 这样两个并发 apply 不会同时做“查闸门 → 写 carrier → 写 OMK”。
        val now = System.currentTimeMillis()
        val candidate = KeyboxPoolRepository.Candidate(
            id = "concurrent",
            source = "test",
            sourceUrl = "asset://test",
            fetchedAt = now,
            sourceModifiedAt = null,
            validFrom = now - 1_000L,
            expiresAt = now + 86_400_000L,
            keyCount = 1,
            xml = ByteArray(0),
        )
        val app = RuntimeEnvironment.getApplication()
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        val jobs = (1..2).map {
            launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                KeyboxPoolRepository.applyDetailed(app, candidate) {
                    val current = active.incrementAndGet()
                    maxActive.updateAndGet { maxOf(it, current) }
                    delay(40)
                    active.decrementAndGet()
                    KeyboxGate.Evaluation(KeyboxGate.Verdict.BLOCKED_TRUE_LOCKED)
                }
            }
        }
        jobs.forEach { it.join() }
        assertEquals(1, maxActive.get())
    }

    @Test
    fun omkCarrierValidationRequiresEcOnlyValidBox() {
        val fixture = omkFixture()
        assumeTrue("repository keybox-omk.xml fixture not found", fixture != null)
        assertTrue(
            "bundled EC-only OMK carrier must validate",
            KeyboxPoolRepository.validateOmkCarrierXml(fixture!!.readBytes()),
        )
        // 双钥（EC+RSA）箱不能当成 OMK carrier；空/损坏输入不能通过。
        assertFalse(KeyboxPoolRepository.validateOmkCarrierXml(bundledKeybox()))
        assertFalse(KeyboxPoolRepository.validateOmkCarrierXml(ByteArray(0)))
        assertFalse(KeyboxPoolRepository.validateOmkCarrierXml("<AndroidAttestation/>".toByteArray()))
    }

    @Test
    fun bundledKeyboxRootMatchesGoogleAnchorAndIsNotRkp() {
        val text = bundledKeybox().toString(Charsets.UTF_8)
        val lastPem = Regex(
            "-----BEGIN CERTIFICATE-----.*?-----END CERTIFICATE-----",
            RegexOption.DOT_MATCHES_ALL,
        ).findAll(text).last().value
        val root = CertificateFactory.getInstance("X.509")
            .generateCertificate(lastPem.byteInputStream()) as X509Certificate
        assertEquals("google", KeyboxPoolRepository.rootKindFor(root))
    }

    @Test
    fun applyEntryPointsArePrivateAndGated() {
        // M-6: the ungated public applyBytes/installOmkCopy entry points are gone;
        // the only write path is applyDetailed, which checks the boot gate.
        val methods = KeyboxPoolRepository::class.java.declaredMethods
        assertTrue(methods.none { it.name == "applyBytes" || it.name == "installOmkCopy" })
        val source = java.io.File(
            "src/main/java/me/weishu/kernelsu/ui/screen/tools/KeyboxPoolRepository.kt",
        ).let { if (it.isFile) it else java.io.File("app/" + it.path) }.readText()
        assertTrue("only private *Locked write helpers may exist",
            source.contains("private suspend fun applyBytesLocked") &&
                source.contains("private suspend fun installOmkCopyLocked"))
        assertFalse(source.contains("suspend fun applyBytes("))
        assertFalse(source.contains("suspend fun installOmkCopy("))
        // applyDetailedLocked must call gate() before any carrier/OMK write.
        val locked = source.substring(source.indexOf("private suspend fun applyDetailedLocked"))
        assertTrue(locked.indexOf("gate()") < locked.indexOf("applyBytesLocked(context"))
        assertTrue(locked.indexOf("applyBytesLocked(context") < locked.indexOf("installOmkCopyLocked(context"))
    }

    @Test
    fun crossProcessLockMatchesEngineLockFileAndIsBestEffort() {
        // M-6: manager must flock the same file as keybox-feed.sh's keybox_lock().
        val engine = java.io.File(
            "../../userspace/ksud/builtin/tricky_store/keybox-feed.sh",
        ).let { if (it.isFile) it else java.io.File("userspace/ksud/builtin/tricky_store/keybox-feed.sh") }
        assumeTrue("engine keybox-feed.sh not found from test cwd", engine.isFile)
        val engineSource = engine.readText()
        assertTrue(engineSource.contains("exec 9>\"\$RUNTIME/.keybox-update.lock\""))
        assertEquals("/data/adb/tricky_store/.keybox-update.lock", KeyboxPoolRepository.CROSS_PROCESS_LOCK)

        val prelude = KeyboxPoolRepository.crossProcessLockPrelude()
        assertTrue(prelude.contains("exec 9>'/data/adb/tricky_store/.keybox-update.lock'"))
        assertTrue(prelude.contains("command -v flock"))
        assertTrue(prelude.contains("flock -w 15 9"))
        assertTrue(prelude.contains("busybox"))
        // Missing flock/busybox must not fail the write script.
        assertTrue(prelude.contains("|| true"))
        val source = java.io.File(
            "src/main/java/me/weishu/kernelsu/ui/screen/tools/KeyboxPoolRepository.kt",
        ).let { if (it.isFile) it else java.io.File("app/" + it.path) }.readText()
        assertEquals(2, Regex("append\\(crossProcessLockPrelude\\(\\)\\)").findAll(source).count())
    }

    /** PKCS#8 PrivateKeyInfo 里的 ECPrivateKey 原始 SEC1 字节。 */
    private fun pkcs8InnerPrivateKey(pkcs8: ByteArray): ByteArray {
        val content = derBodyOffset(pkcs8)
        val afterVersion = derEndOffset(pkcs8, content)
        val afterAlgorithm = derEndOffset(pkcs8, afterVersion)
        return pkcs8.copyOfRange(derBodyOffset(pkcs8.copyOfRange(afterAlgorithm, pkcs8.size)) + afterAlgorithm, derEndOffset(pkcs8, afterAlgorithm))
    }
}
