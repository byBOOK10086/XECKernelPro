package me.weishu.kernelsu.data.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HttpsUrlPolicyTest {
    @Test fun acceptsHttpsEndpointsAndPreservesQueries() {
        listOf(
            "https://modules.example.com/api/index.json",
            "HTTPS://themes.example.com/catalog.json?v=4",
            "  https://cdn.example.com:8443/themes.json?rev=2  ",
            "https://192.0.2.10/index.json",
            "https://[2001:db8::1]:9443/index.json?cache=4",
        ).forEach { raw ->
            assertEquals(raw.trim(), HttpsUrlPolicy.normalize(raw))
        }
    }

    @Test fun rejectsCleartextAndUnsupportedSchemes() {
        listOf(
            "http://modules.example.com/index.json",
            "HTTP://modules.example.com/index.json",
            "ftp://modules.example.com/index.json",
            "file:///data/index.json",
            "content://themes/index.json",
            "modules.example.com/index.json",
            "https:modules.example.com/index.json",
        ).forEach { raw -> assertNull("expected rejected: $raw", HttpsUrlPolicy.normalize(raw)) }
    }

    @Test fun rejectsCredentialsFragmentsAndMalformedUrls() {
        listOf(
            "https://user:password@modules.example.com/index.json",
            "https://user@modules.example.com/index.json",
            "https://modules.example.com/index.json#section",
            "https://modules.example.com/index.json#",
            "https://modules.example.com/index.json evil",
            "https://modules.example.com/index.json\ninvalid",
            "https://modules.example.com/index.json\tinvalid",
            "https://modules.example.com\\@evil.example/index.json",
            "https://",
            "https:///index.json",
            "https://modules.example.com:0/index.json",
            "https://modules.example.com:65536/index.json",
            "https://modules.example.com:not-a-port/index.json",
            "https://[]/index.json",
            "https:///index.json?x=1",
            "",
            "   ",
        ).forEach { raw -> assertNull("expected rejected: $raw", HttpsUrlPolicy.normalize(raw)) }
    }
}
