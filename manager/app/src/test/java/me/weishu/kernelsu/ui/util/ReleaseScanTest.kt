package me.weishu.kernelsu.ui.util

import android.app.Application
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 回归用例：GitHub `/releases` 的顺序不可信。
 *
 * 2026-12-06 发 v31460 时，`/releases` 把 v31460 排在第 18 位、前面仍是 v31459，
 * 于是"取第一条"的旧实现会让所有 31459 用户永远收不到更新；同年 11 月
 * v31457→v31458 已经踩过一次同样的坑（当时的办法是手动把旧 APK 改名成 .bak）。
 * 这里固定住新语义：只看 versionCode，不看列表位置。
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ReleaseScanTest {
    private fun release(tag: String, draft: Boolean, assets: List<Pair<String, String>>): JSONObject {
        val json = JSONObject()
        json.put("tag_name", tag)
        json.put("draft", draft)
        json.put("body", "body-$tag")
        val array = JSONArray()
        for ((name, url) in assets) {
            array.put(
                JSONObject()
                    .put("name", name)
                    .put("browser_download_url", url)
                    .put("download_count", 1),
            )
        }
        json.put("assets", array)
        return json
    }

    @Test
    fun picksHighestVersionNoMatterWhereItSitsInTheList() {
        val releases = JSONArray()
        releases.put(release("v31438-8d7be5c1", true, listOf("x_31438-release.apk" to "https://github.com/example/app/releases/download/v31438/app.apk")))
        releases.put(release("v31459-2e209b84", false, listOf("x_31459-release.apk" to "https://github.com/example/app/releases/download/v31459/app.apk")))
        releases.put(release("v31460-d19cdd86", false, listOf("x_31460-release.apk" to "https://github.com/example/app/releases/download/v31460/app.apk")))
        releases.put(release("v31458-7e045d29", false, listOf("x_31458-release.apk" to "https://github.com/example/app/releases/download/v31458/app.apk")))

        val picked = pickLatestApk(releases)

        assertEquals(31460, picked.versionCode)
        assertEquals("https://github.com/example/app/releases/download/v31460/app.apk", picked.downloadUrl)
        assertEquals("body-v31460-d19cdd86", picked.changelog)
        assertEquals(4L, picked.downloadCount)
    }

    @Test
    fun skipsDraftsAndRenamedAssets() {
        val releases = JSONArray()
        releases.put(release("v31461", true, listOf("x_31461-release.apk" to "https://github.com/example/app/releases/download/v31461/app.apk")))
        releases.put(release("v31459-2e209b84", false, listOf("x_31459-release.apk.bak" to "https://github.com/example/app/releases/download/v31459bak/app.apk")))
        releases.put(release("v31455-a1a31b3d", false, listOf("x_31455-release.apk" to "https://github.com/example/app/releases/download/v31455/app.apk")))

        val picked = pickLatestApk(releases)

        assertEquals(31455, picked.versionCode)
        assertEquals("https://github.com/example/app/releases/download/v31455/app.apk", picked.downloadUrl)
    }

    @Test
    fun noReleasesMeansNoUpdate() {
        val picked = pickLatestApk(JSONArray())

        assertEquals(0, picked.versionCode)
        assertEquals("", picked.downloadUrl)
    }
}
