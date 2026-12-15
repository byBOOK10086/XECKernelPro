package me.weishu.kernelsu.ui.screen.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
