package me.weishu.kernelsu.ui.util

import android.app.Application
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** M-4: update channel integrity parsing (site sha256, GitHub prerelease skip, digest validation). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloaderTest {
    private val sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    private fun release(
        tag: String,
        draft: Boolean = false,
        prerelease: Boolean = false,
        assets: List<JSONObject> = emptyList(),
    ) = JSONObject()
        .put("tag_name", tag)
        .put("draft", draft)
        .put("prerelease", prerelease)
        .put("body", "notes for $tag")
        .put("assets", JSONArray(assets))

    private fun asset(name: String, url: String, digest: String? = null, downloads: Int = 0) =
        JSONObject()
            .put("name", name)
            .put("browser_download_url", url)
            .put("download_count", downloads)
            .apply { if (digest != null) put("digest", digest) }

    @Test fun siteVersionJsonParsesSha256() {
        val info = parseSiteVersionJson(
            """{"versionCode":31467,"tag":"v31467","apkName":"a_31467-release.apk",""" +
                """"apkUrl":"https://example.invalid/a.apk","changelog":"notes","sha256":"$sha"}""",
        )
        assertEquals(31467, info.versionCode)
        assertEquals(sha, info.sha256)
    }

    @Test fun siteVersionJsonWithoutSha256StillOffersUpdateButLeavesDigestEmpty() {
        val info = parseSiteVersionJson(
            """{"versionCode":31467,"apkUrl":"https://example.invalid/a.apk","changelog":"notes"}""",
        )
        assertEquals(31467, info.versionCode)
        assertEquals("", info.sha256)
    }

    @Test fun siteVersionJsonRejectsMalformedDigest() {
        val info = parseSiteVersionJson(
            """{"versionCode":31467,"apkUrl":"https://example.invalid/a.apk","sha256":"not-a-hash"}""",
        )
        assertEquals("", info.sha256)
        assertNull(normalizeSha256("zzzz"))
        assertNull(normalizeSha256(sha.dropLast(1)))
        assertEquals(sha, normalizeSha256("  ${sha.uppercase()}  "))
    }

    @Test fun pickLatestApkSkipsPrereleaseEvenWithHigherVersionCode() {
        val stable = release(
            "v31467",
            assets = listOf(
                asset("XECKernel_31467-release.apk", "https://github.com/o/r/releases/download/v31467/a.apk"),
            ),
        )
        val pre = release(
            "v31468-rc1",
            prerelease = true,
            assets = listOf(
                asset("XECKernel_31468-release.apk", "https://github.com/o/r/releases/download/v31468/a.apk"),
            ),
        )
        val info = pickLatestApk(JSONArray(listOf(pre, stable)))
        assertEquals(31467, info.versionCode)
        assertTrue(info.downloadUrl.contains("31467"))
    }

    @Test fun pickLatestApkStillSkipsDraftsAndTakesHighestStable() {
        val draft = release(
            "v31469",
            draft = true,
            assets = listOf(asset("XECKernel_31469-release.apk", "https://github.com/o/r/releases/download/v31469/a.apk")),
        )
        val older = release(
            "v31466",
            assets = listOf(asset("XECKernel_31466-release.apk", "https://github.com/o/r/releases/download/v31466/a.apk")),
        )
        val newer = release(
            "v31467",
            assets = listOf(
                asset(
                    "XECKernel_31467-release.apk",
                    "https://github.com/o/r/releases/download/v31467/a.apk",
                    digest = "sha256:$sha",
                ),
            ),
        )
        val info = pickLatestApk(JSONArray(listOf(older, draft, newer)))
        assertEquals(31467, info.versionCode)
        assertEquals(sha, info.sha256)
    }

    @Test fun githubAssetDigestIsNormalizedAndOptional() {
        val noDigest = release(
            "v31467",
            assets = listOf(asset("XECKernel_31467-release.apk", "https://github.com/o/r/releases/download/v31467/a.apk")),
        )
        assertEquals("", pickLatestApk(JSONArray(listOf(noDigest))).sha256)
        val withDigest = release(
            "v31467",
            assets = listOf(
                asset(
                    "XECKernel_31467-release.apk",
                    "https://github.com/o/r/releases/download/v31467/a.apk",
                    digest = "sha256:${sha.uppercase()}",
                ),
            ),
        )
        assertEquals(sha, pickLatestApk(JSONArray(listOf(withDigest))).sha256)
    }

    @Test fun verifyHelperRejectsMissingOrMalformedExpectation() {
        // The helper fails closed before touching the Uri when the expected digest is
        // absent/invalid; a null context can never be dereferenced on that path.
        assertFalse(verifyDownloadedApkSha256(null, android.net.Uri.EMPTY, ""))
        assertFalse(verifyDownloadedApkSha256(null, android.net.Uri.EMPTY, "deadbeef"))
    }

    @Test fun unsafeMetadataCannotReplaceTheLastGoodRelease() {
        for (url in listOf("http://example.invalid/app.apk", "file:///local", "https://u@example.invalid/app.apk")) {
            val body = org.json.JSONObject().put("versionCode", 123).put("apkUrl", url)
            assertEquals(0, parseSiteVersionJson(body.toString()).versionCode)
        }
        val valid = org.json.JSONObject().put("versionCode", 123).put("apkUrl", "https://example.invalid/app.apk")
            .put("xunlei", org.json.JSONObject().put("url", "http://pan.xunlei.com/example"))
        assertEquals("", parseSiteVersionJson(valid.toString()).xunleiUrl)
    }

    @Test fun mirrorAssetComparisonUsesCanonicalOriginAndEnforcesApkPath() {
        assertTrue(
            isAllowedUpdateAssetUrl(
                "https://CDN.Example.Test:443",
                "https://cdn.example.test/d/apk/app_31467-release.apk",
            ),
        )
        assertTrue(
            isAllowedUpdateAssetUrl(
                "https://cdn.example.test",
                "https://CDN.EXAMPLE.TEST/d/apk/app.apk?token=ok",
            ),
        )
        assertFalse(
            isAllowedUpdateAssetUrl(
                "https://cdn.example.test",
                "https://cdn.example.test/other/app.apk",
            ),
        )
        assertFalse(
            isAllowedUpdateAssetUrl(
                "https://cdn.example.test:8443",
                "https://cdn.example.test/d/apk/app.apk",
            ),
        )
        assertFalse(
            isAllowedUpdateAssetUrl(
                "https://cdn.example.test",
                "https://cdn.example.test.evil.test/d/apk/app.apk",
            ),
        )
        for (path in listOf(
            "/d/apk/../outside.apk",
            "/d/apk/%2e%2e/outside.apk",
            "/d/apk//outside.apk",
        )) {
            assertFalse(
                "expected traversal to be rejected: $path",
                isAllowedUpdateAssetUrl("https://cdn.example.test", "https://cdn.example.test$path"),
            )
        }
        assertTrue(
            isAllowedUpdateAssetUrl(
                "https://cdn.example.test",
                "https://cdn.example.test/d/apk/./outside.apk",
            ),
        )
    }
}
