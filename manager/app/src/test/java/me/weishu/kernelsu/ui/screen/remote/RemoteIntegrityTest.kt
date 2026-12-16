package me.weishu.kernelsu.ui.screen.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteIntegrityTest {
    private val digest =
        "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    @Test fun annotateAndParsePreservePlanAndSha256() {
        val annotated = RemoteEntry.annotate("https://example.com/mod.zip", "volup=yes", digest.uppercase())
        val parsed = RemoteEntry.parse(annotated)
        assertEquals("https://example.com/mod.zip", parsed.url)
        assertEquals("volup=yes", parsed.planText)
        assertEquals(digest, parsed.sha256)

        // 再次 annotate（例如出码时改脚本）必须保留已有摘要，而不是把它丢掉。
        val reannotated = RemoteEntry.annotate(annotated, "volup=no")
        assertEquals(digest, RemoteEntry.parse(reannotated).sha256)
        assertEquals("volup=no", RemoteEntry.parse(reannotated).planText)
    }

    @Test fun malformedDigestIsIgnoredAndNeverAccepted() {
        val bad = "https://example.com/mod.zip#sha256=not-a-digest"
        assertNull(RemoteEntry.parse(bad).sha256)
        val short = RemoteEntry.annotate("https://example.com/mod.zip", "", "abc123")
        assertNull(RemoteEntry.parse(short).sha256)
    }

    @Test fun plainLinkWithoutFragmentHasNoSummary() {
        val parsed = RemoteEntry.parse(" https://example.com/mod.zip ")
        assertEquals("https://example.com/mod.zip", parsed.url)
        assertNull(parsed.sha256)
        assertEquals("", parsed.planText)
    }

    // 由生产签发私钥（离线保存，不入库）用 scripts/sign_remote_module.py 同款规范串生成。
    // 这个向量固定住 Python 签发端与 Kotlin 验签端的 canonical/编码一致性。
    private val signedVector =
        "https://example.com/mod.zip#xec=volup%3Dyes&sha256=$digest" +
            "&sig=MEQCIH4ECYqYGLbnx_psNhckEv0g9ZxISoYG1Lj7Eim6a_XcAiAVp6H3wzAp4en25-jDDtBq9jpMg6atA_v2ima8CZIU2Q"

    @Test fun signedReleaseVectorVerifiesWithPinnedKey() {
        val entry = RemoteEntry.parse(signedVector)
        assertEquals("volup=yes", entry.planText)
        assertEquals(digest, entry.sha256)
        assertTrue(RemoteModuleSignature.verify(entry))

        // 篡改 URL / 摘要 / 脚本任一字段，签名必须失效。
        assertFalse(RemoteModuleSignature.verify(entry.copy(url = "https://evil.example/mod.zip")))
        assertFalse(RemoteModuleSignature.verify(entry.copy(planText = "volup=no")))
        assertFalse(
            RemoteModuleSignature.verify(
                entry.copy(sha256 = "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff"),
            ),
        )
        assertFalse(RemoteModuleSignature.verify(entry.copy(signature = null)))
    }

    @Test fun annotateKeepsSignatureAndUnsignedDigestOnlyLinksNeverVerify() {
        val composed = RemoteEntry.annotate("https://example.com/mod.zip", "volup=yes", digest, "aW52YWxpZA")
        assertEquals("aW52YWxpZA", RemoteEntry.parse(composed).signature)
        assertFalse(RemoteModuleSignature.verify(RemoteEntry.parse(composed)))

        val digestOnly = RemoteEntry.parse(RemoteEntry.annotate("https://example.com/mod.zip", "", digest))
        assertNull(digestOnly.signature)
        assertFalse(RemoteModuleSignature.verify(digestOnly))
        assertFalse(RemoteModuleSignature.verify(RemoteEntry.parse("https://example.com/mod.zip")))
    }
}
