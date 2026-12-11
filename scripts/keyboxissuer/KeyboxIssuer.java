import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.text.SimpleDateFormat;
import java.util.Base64;
import java.util.Date;
import java.util.TimeZone;

/**
 * Offline self-signed keybox generator (EC-only, OMK-compatible).
 *
 * Same job as scripts/keybox_selfsign.py but with zero dependencies: hand-rolled
 * DER writer + java.security EC keygen/signatures. This is the reference used to
 * port the logic into the app (KeyboxIssuer.kt).
 *
 * Output: AndroidAttestation XML with one EC keybox: SEC1 private key, leaf cert
 * signed by a local root CA. Roots to a local CA, so it can NOT pass Play
 * Integrity STRONG — callers must label it as such.
 */
public final class KeyboxIssuer {

    // ---------- minimal DER writer ----------
    private static byte[] tlv(int tag, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        int len = content.length;
        if (len < 0x80) {
            out.write(len);
        } else if (len < 0x100) {
            out.write(0x81);
            out.write(len);
        } else if (len < 0x10000) {
            out.write(0x82);
            out.write((len >> 8) & 0xff);
            out.write(len & 0xff);
        } else {
            out.write(0x83);
            out.write((len >> 16) & 0xff);
            out.write((len >> 8) & 0xff);
            out.write(len & 0xff);
        }
        out.write(content, 0, content.length);
        return out.toByteArray();
    }

    private static byte[] seq(byte[]... parts) { return tlv(0x30, concat(parts)); }
    private static byte[] set(byte[]... parts) { return tlv(0x31, concat(parts)); }
    private static byte[] explicit(int n, byte[] content) { return tlv(0xA0 + n, content); }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) out.write(p, 0, p.length);
        return out.toByteArray();
    }

    private static byte[] integer(BigInteger v) { return tlv(0x02, v.toByteArray()); }

    private static byte[] oid(String dotted) {
        String[] parts = dotted.split("\\.");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(Integer.parseInt(parts[0]) * 40 + Integer.parseInt(parts[1]));
        for (int i = 2; i < parts.length; i++) {
            long v = Long.parseLong(parts[i]);
            int shift = 0;
            while ((v >> (7 * (shift + 1))) > 0) shift++;
            while (shift >= 0) {
                int b = (int) ((v >> (7 * shift)) & 0x7f);
                if (shift != 0) b |= 0x80;
                out.write(b);
                shift--;
            }
        }
        return tlv(0x06, out.toByteArray());
    }

    private static byte[] utf8(String s) { return tlv(0x0C, s.getBytes(StandardCharsets.UTF_8)); }
    private static byte[] bitString(byte[] content) { return tlv(0x03, concat(new byte[]{0}, content)); }
    private static byte[] nullValue() { return tlv(0x05, new byte[0]); }

    private static byte[] utcTime(Date d) {
        SimpleDateFormat f = new SimpleDateFormat("yyMMddHHmmss'Z'");
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return tlv(0x17, f.format(d).getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] name(String cn) {
        return seq(set(seq(oid("2.5.4.3"), utf8(cn))));
    }

    private static byte[] basicConstraints(boolean ca) {
        byte[] value = ca ? seq(tlv(0x01, new byte[]{(byte) 0xff})) : seq();
        return seq(oid("2.5.29.19"), tlv(0x01, new byte[]{(byte) 0xff}), tlv(0x04, value));
    }

    private static final byte[] ECDSA_WITH_SHA256 = seq(oid("1.2.840.10045.4.3.2"));

    private static byte[] makeCert(String subjectCn, String issuerCn,
                                   java.security.PublicKey subjectKey,
                                   java.security.PrivateKey signerKey,
                                   BigInteger serial, Date notBefore, Date notAfter,
                                   boolean isCa) throws Exception {
        byte[] tbs = seq(
                explicit(0, integer(BigInteger.valueOf(2))),
                integer(serial),
                ECDSA_WITH_SHA256,
                name(issuerCn),
                seq(utcTime(notBefore), utcTime(notAfter)),
                name(subjectCn),
                subjectKey.getEncoded(),
                explicit(3, seq(basicConstraints(isCa)))
        );
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(signerKey, new SecureRandom());
        s.update(tbs);
        byte[] sig = s.sign();
        return seq(tbs, ECDSA_WITH_SHA256, bitString(sig));
    }

    /** Extract the 32-byte private scalar from a PKCS#8 EC key. */
    private static byte[] privateScalar(byte[] pkcs8) {
        int[] pos = {0};
        expect(pkcs8, pos, 0x30); skipLen(pkcs8, pos);
        expect(pkcs8, pos, 0x02); pos[0] += readLen(pkcs8, pos);   // version
        expect(pkcs8, pos, 0x30); pos[0] += readLen(pkcs8, pos);   // AlgorithmIdentifier
        expect(pkcs8, pos, 0x04); int len = readLen(pkcs8, pos);   // inner OCTET STRING = ECPrivateKey
        int innerStart = pos[0];
        int[] p2 = {innerStart};
        expect(pkcs8, p2, 0x30); skipLen(pkcs8, p2);
        expect(pkcs8, p2, 0x02); p2[0] += readLen(pkcs8, p2);      // INTEGER 1
        expect(pkcs8, p2, 0x04); int slen = readLen(pkcs8, p2);    // OCTET STRING scalar
        byte[] scalar = new byte[slen];
        System.arraycopy(pkcs8, p2[0], scalar, 0, slen);
        return scalar;
    }

    /** RFC 5915 ECPrivateKey: SEQUENCE{1, privateKey, [0] curve OID, [1] publicKey}. */
    private static byte[] sec1(byte[] scalar, java.security.PublicKey pub) throws Exception {
        java.security.interfaces.ECPublicKey ec = (java.security.interfaces.ECPublicKey) pub;
        byte[] x = fixed32(ec.getW().getAffineX());
        byte[] y = fixed32(ec.getW().getAffineY());
        byte[] point = new byte[65];
        point[0] = 0x04;
        System.arraycopy(x, 0, point, 1, 32);
        System.arraycopy(y, 0, point, 33, 32);
        return seq(
                integer(BigInteger.ONE),
                tlv(0x04, scalar),
                explicit(0, oid("1.2.840.10045.3.1.7")),
                explicit(1, bitString(point))
        );
    }

    private static byte[] fixed32(BigInteger v) {
        byte[] raw = v.toByteArray();
        byte[] out = new byte[32];
        if (raw.length > 32) {
            System.arraycopy(raw, raw.length - 32, out, 0, 32);
        } else {
            System.arraycopy(raw, 0, out, 32 - raw.length, raw.length);
        }
        return out;
    }

    private static void expect(byte[] b, int[] pos, int tag) {
        if ((b[pos[0]] & 0xff) != tag) throw new IllegalStateException("DER: expected tag " + tag + " at " + pos[0]);
        pos[0]++;
    }

    private static int readLen(byte[] b, int[] pos) {
        int first = b[pos[0]++] & 0xff;
        if (first < 0x80) return first;
        int n = first & 0x7f;
        int v = 0;
        for (int i = 0; i < n; i++) v = (v << 8) | (b[pos[0]++] & 0xff);
        return v;
    }

    private static void skipLen(byte[] b, int[] pos) { readLen(b, pos); }

    private static String pem(String label, byte[] der) {
        String b64 = Base64.getEncoder().encodeToString(der);
        StringBuilder sb = new StringBuilder();
        sb.append("-----BEGIN ").append(label).append("-----\n");
        for (int i = 0; i < b64.length(); i += 64) {
            sb.append(b64, i, Math.min(i + 64, b64.length())).append('\n');
        }
        sb.append("-----END ").append(label).append("-----");
        return sb.toString();
    }

    public static String build(int days, String deviceId) throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"), new SecureRandom());
        KeyPair root = g.generateKeyPair();
        KeyPair dev = g.generateKeyPair();

        Date now = new Date();
        Date rootEnd = new Date(now.getTime() + (days + 1825L) * 86400000L);
        Date leafEnd = new Date(now.getTime() + days * 86400000L);
        Date start = new Date(now.getTime() - 86400000L);

        byte[] rootDer = makeCert("XEC Local Root CA", "XEC Local Root CA",
                root.getPublic(), root.getPrivate(), new BigInteger(64, new SecureRandom()),
                start, rootEnd, true);
        byte[] leafDer = makeCert("XEC Local Device", "XEC Local Root CA",
                dev.getPublic(), root.getPrivate(), new BigInteger(64, new SecureRandom()),
                start, leafEnd, false);

        java.security.interfaces.ECPrivateKey ecPriv =
                (java.security.interfaces.ECPrivateKey) dev.getPrivate();
        String sec1 = pem("EC PRIVATE KEY", sec1(fixed32(ecPriv.getS()), dev.getPublic()));
        String leafPem = pem("CERTIFICATE", leafDer);
        String rootPem = pem("CERTIFICATE", rootDer);

        StringBuilder xml = new StringBuilder();
        xml.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        xml.append("<AndroidAttestation>\n");
        xml.append("    <NumberOfKeyboxes>1</NumberOfKeyboxes>\n");
        xml.append("    <Keybox DeviceID=\"").append(deviceId).append("\">\n");
        xml.append("        <Key algorithm=\"ecdsa\">\n");
        xml.append("            <PrivateKey format=\"pem\">\n").append(sec1).append("\n");
        xml.append("            </PrivateKey>\n");
        xml.append("            <CertificateChain>\n");
        xml.append("                <NumberOfCertificates>2</NumberOfCertificates>\n");
        xml.append("                <Certificate format=\"pem\">\n").append(leafPem).append("\n");
        xml.append("                </Certificate>\n");
        xml.append("                <Certificate format=\"pem\">\n").append(rootPem).append("\n");
        xml.append("                </Certificate>\n");
        xml.append("            </CertificateChain>\n");
        xml.append("        </Key>\n");
        xml.append("    </Keybox>\n");
        xml.append("</AndroidAttestation>\n");
        return xml.toString();
    }

    public static void main(String[] args) throws Exception {
        int days = args.length > 0 ? Integer.parseInt(args[0]) : 1825;
        String out = args.length > 1 ? args[1] : "keybox-selfsigned.xml";
        String xml = build(days, "xec-local-selfsigned");
        java.nio.file.Files.write(java.nio.file.Paths.get(out),
                xml.getBytes(StandardCharsets.UTF_8));
        System.out.println("wrote " + out + " bytes=" + xml.length());
    }
}
