package me.weishu.kernelsu.ui.util

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 离线自签 keybox 生成器（EC-only，OMK 能吃的格式）。
 *
 * 为什么要它：OMK 1.3.0-7742865 只认 SEC1(EC) 私钥、RSA 路径是坏的（连它自带模板都解析
 * 失败），所以给引擎的箱子必须是 EC-only。离线生成不需要任何云端，正好满足「刷入 KMI 时
 * 本地自动生成」。
 *
 * **能力边界（必须在 UI 上写清楚）**：链根到本地 CA，不是 Google Key Attestation CA，
 * 因此**过不了 Play Integrity 的 STRONG**。它只适合"本地检查/自用"，不能标成强完整性。
 *
 * 算法与 `scripts/keyboxissuer/KeyboxIssuer.java` 完全一致（那版已用 X.509 校验过：
 * 私钥与叶证书公钥匹配、叶签名可被根验通）。这里不引入任何第三方库，DER 是手写的。
 */
object KeyboxIssuer {

    private const val OID_ECDSA_SHA256 = "1.2.840.10045.4.3.2"
    private const val OID_PRIME256V1 = "1.2.840.10045.3.1.7"
    private const val OID_CN = "2.5.4.3"
    private const val OID_BASIC_CONSTRAINTS = "2.5.29.19"

    /** 生成一份 EC-only 自签 keybox 的 XML。 */
    fun issueSelfSigned(
        days: Int = 1825,
        deviceId: String = "xec-local-selfsigned",
        rootCn: String = "XEC Local Root CA",
        deviceCn: String = "XEC Local Device",
    ): String {
        val gen = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
        }
        val root = gen.generateKeyPair()
        val device = gen.generateKeyPair()

        val now = System.currentTimeMillis()
        val start = Date(now - DAY_MILLIS)
        val leafEnd = Date(now + days.toLong() * DAY_MILLIS)
        val rootEnd = Date(now + (days + 1825L) * DAY_MILLIS)

        val rootDer = makeCert(rootCn, rootCn, root.public, root.private, start, rootEnd, isCa = true)
        val leafDer = makeCert(deviceCn, rootCn, device.public, root.private, start, leafEnd, isCa = false)

        val sec1 = pem("EC PRIVATE KEY", sec1Der(
            fixed32((device.private as ECPrivateKey).s),
            device.public as ECPublicKey,
        ))

        return buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            append("<AndroidAttestation>\n")
            append("    <NumberOfKeyboxes>1</NumberOfKeyboxes>\n")
            append("    <Keybox DeviceID=\"").append(deviceId).append("\">\n")
            append("        <Key algorithm=\"ecdsa\">\n")
            append("            <PrivateKey format=\"pem\">\n").append(sec1).append('\n')
            append("            </PrivateKey>\n")
            append("            <CertificateChain>\n")
            append("                <NumberOfCertificates>2</NumberOfCertificates>\n")
            append("                <Certificate format=\"pem\">\n")
            append(pem("CERTIFICATE", leafDer)).append('\n')
            append("                </Certificate>\n")
            append("                <Certificate format=\"pem\">\n")
            append(pem("CERTIFICATE", rootDer)).append('\n')
            append("                </Certificate>\n")
            append("            </CertificateChain>\n")
            append("        </Key>\n")
            append("    </Keybox>\n")
            append("</AndroidAttestation>\n")
        }
    }

    private const val DAY_MILLIS = 86_400_000L

    // ------------------------------------------------------------------ DER

    private fun tlv(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val len = content.size
        when {
            len < 0x80 -> out.write(len)
            len < 0x100 -> {
                out.write(0x81); out.write(len)
            }
            len < 0x10000 -> {
                out.write(0x82); out.write(len shr 8 and 0xff); out.write(len and 0xff)
            }
            else -> {
                out.write(0x83)
                out.write(len shr 16 and 0xff); out.write(len shr 8 and 0xff); out.write(len and 0xff)
            }
        }
        out.write(content, 0, content.size)
        return out.toByteArray()
    }

    private fun concat(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        parts.forEach { out.write(it, 0, it.size) }
        return out.toByteArray()
    }

    private fun seq(vararg parts: ByteArray) = tlv(0x30, concat(*parts))
    private fun set(vararg parts: ByteArray) = tlv(0x31, concat(*parts))
    private fun explicitNo(n: Int, content: ByteArray) = tlv(0xA0 + n, content)
    private fun integer(v: BigInteger) = tlv(0x02, v.toByteArray())
    private fun octetString(b: ByteArray) = tlv(0x04, b)
    private fun nullValue() = tlv(0x05, ByteArray(0))
    private fun utf8(s: String) = tlv(0x0C, s.toByteArray(Charsets.UTF_8))
    private fun bitString(content: ByteArray) = tlv(0x03, concat(byteArrayOf(0), content))

    private fun oid(dotted: String): ByteArray {
        val parts = dotted.split(".")
        val out = ByteArrayOutputStream()
        out.write(parts[0].toInt() * 40 + parts[1].toInt())
        for (i in 2 until parts.size) {
            var v = parts[i].toLong()
            var shift = 0
            while ((v shr (7 * (shift + 1))) > 0) shift++
            while (shift >= 0) {
                var b = ((v shr (7 * shift)) and 0x7f).toInt()
                if (shift != 0) b = b or 0x80
                out.write(b)
                shift--
            }
        }
        return tlv(0x06, out.toByteArray())
    }

    private fun utcTime(d: Date): ByteArray {
        val f = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        return tlv(0x17, f.format(d).toByteArray(Charsets.US_ASCII))
    }

    private fun name(cn: String) = seq(set(seq(oid(OID_CN), utf8(cn))))

    private fun basicConstraints(ca: Boolean): ByteArray {
        val value = if (ca) seq(tlv(0x01, byteArrayOf(0xFF.toByte()))) else seq()
        return seq(oid(OID_BASIC_CONSTRAINTS), tlv(0x01, byteArrayOf(0xFF.toByte())), octetString(value))
    }

    private fun makeCert(
        subjectCn: String,
        issuerCn: String,
        subjectKey: java.security.PublicKey,
        signerKey: java.security.PrivateKey,
        notBefore: Date,
        notAfter: Date,
        isCa: Boolean,
    ): ByteArray {
        val sigAlg = seq(oid(OID_ECDSA_SHA256))
        val serial = BigInteger(64, SecureRandom()).abs().add(BigInteger.ONE)
        val tbs = seq(
            explicitNo(0, integer(BigInteger.valueOf(2))),
            integer(serial),
            sigAlg,
            name(issuerCn),
            seq(utcTime(notBefore), utcTime(notAfter)),
            name(subjectCn),
            subjectKey.encoded,
            explicitNo(3, seq(basicConstraints(isCa))),
        )
        val s = Signature.getInstance("SHA256withECDSA")
        s.initSign(signerKey, SecureRandom())
        s.update(tbs)
        return seq(tbs, sigAlg, bitString(s.sign()))
    }

    /** RFC 5915：SEQUENCE{1, privateKey, [0] curve OID, [1] publicKey}。 */
    private fun sec1Der(scalar: ByteArray, pub: ECPublicKey): ByteArray {
        val x = fixed32(pub.w.affineX)
        val y = fixed32(pub.w.affineY)
        val point = ByteArray(65)
        point[0] = 0x04
        System.arraycopy(x, 0, point, 1, 32)
        System.arraycopy(y, 0, point, 33, 32)
        return seq(
            integer(BigInteger.ONE),
            octetString(scalar),
            explicitNo(0, oid(OID_PRIME256V1)),
            explicitNo(1, bitString(point)),
        )
    }

    private fun fixed32(v: BigInteger): ByteArray {
        val raw = v.toByteArray()
        val out = ByteArray(32)
        if (raw.size > 32) {
            System.arraycopy(raw, raw.size - 32, out, 0, 32)
        } else {
            System.arraycopy(raw, 0, out, 32 - raw.size, raw.size)
        }
        return out
    }

    private fun pem(label: String, der: ByteArray): String {
        val b64 = Base64.getEncoder().encodeToString(der)
        return buildString {
            append("-----BEGIN ").append(label).append("-----\n")
            var i = 0
            while (i < b64.length) {
                append(b64, i, minOf(i + 64, b64.length)).append('\n')
                i += 64
            }
            append("-----END ").append(label).append("-----")
        }
    }
}
