package me.weishu.kernelsu.data.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboxFeedPolicyTest {
    @Test fun httpsFeedsAreAccepted() {
        listOf(
            "https://keybox.example.com/xec",
            "https://keybox.example.com:8443/d/keybox/xec?rev=2",
            "https://42.193.123.248:5244/d/keybox/xec",
        ).forEach { url ->
            assertNull("expected allowed: $url", KeyboxFeedPolicy.check(url))
        }
    }

    @Test fun firstPartyHttpMirrorIsAllowedButOtherPlaintextHttpIsRejected() {
        listOf(
            "http://42.193.123.248:5244/d/keybox/xec",
            "HTTP://42.193.123.248:5244/d/keybox/yurikey",
        ).forEach { url ->
            assertNull("first-party mirror should be allowed: $url", KeyboxFeedPolicy.check(url))
        }
        listOf(
            "http://example.com/anything",
            "http://42.193.123.248:5245/d/keybox/xec",
            "http://42.193.123.248/d/keybox/xec",
        ).forEach { url ->
            assertEquals(KeyboxFeedPolicy.BlockReason.HTTPS_REQUIRED, KeyboxFeedPolicy.check(url))
        }
        // 当前 CloudLinks 里的两个第一方镜像必须实际可用（否则真机永久 feed-https_required）。
        val selection = KeyboxFeedPolicy.select(CloudLinks.KEYBOX_URLS)
        assertEquals(CloudLinks.KEYBOX_URLS, selection.allowed)
        assertTrue(selection.blocked.isEmpty())
        assertNull(selection.primaryBlock)
    }

    @Test fun userinfoAndMalformedUrlsAreRejected() {
        // R-09 的 userinfo 绕过：主机白名单解析的是 @ 之前，真正连接却去 evil.example。
        assertEquals(
            KeyboxFeedPolicy.BlockReason.INVALID_URL,
            KeyboxFeedPolicy.check("https://42.193.123.248:5244@evil.example/keybox/xec"),
        )
        assertEquals(
            KeyboxFeedPolicy.BlockReason.INVALID_URL,
            KeyboxFeedPolicy.check("https://user:pass@keybox.example.com/xec"),
        )
        listOf(
            "ftp://keybox.example.com/xec",
            "file:///data/adb/tricky_store/keybox.xml",
            "content://media/external/file/1",
            "https://",
            "https:///keybox",
            "https://keybox.example.com/a b",
            "https://keybox.example.com\\@evil.example/xec",
            "https://keybox.example.com:99999/xec",
            "not a url",
        ).forEach { url ->
            assertEquals("expected invalid: $url", KeyboxFeedPolicy.BlockReason.INVALID_URL, KeyboxFeedPolicy.check(url))
        }
    }

    @Test fun emptyConfigurationIsNoEndpoint() {
        assertEquals(KeyboxFeedPolicy.BlockReason.NO_ENDPOINT, KeyboxFeedPolicy.check(""))
        assertEquals(KeyboxFeedPolicy.BlockReason.NO_ENDPOINT, KeyboxFeedPolicy.check("   "))
        val empty = KeyboxFeedPolicy.select(emptyList())
        assertTrue(empty.allowed.isEmpty())
        assertEquals(KeyboxFeedPolicy.BlockReason.NO_ENDPOINT, empty.primaryBlock)

        val blank = KeyboxFeedPolicy.select(listOf("", " "))
        assertTrue(blank.allowed.isEmpty())
        assertEquals(KeyboxFeedPolicy.BlockReason.NO_ENDPOINT, blank.primaryBlock)
    }

    @Test fun mixedListKeepsOnlyHttpsAndDeduplicates() {
        val selection = KeyboxFeedPolicy.select(
            listOf(
                "http://mirror.example.com/xec",
                "https://mirror.example.com/xec",
                "https://mirror.example.com/xec",
                "https://backup.example.com/xec",
            ),
        )
        assertEquals(
            listOf("https://mirror.example.com/xec", "https://backup.example.com/xec"),
            selection.allowed,
        )
        assertEquals(1, selection.blocked.size)
        assertEquals(KeyboxFeedPolicy.BlockReason.HTTPS_REQUIRED, selection.blocked.first().second)
        // 有可用 HTTPS 源时不应该把整条云端拉取判成被拦截。
        assertNull(selection.primaryBlock)
    }
}
