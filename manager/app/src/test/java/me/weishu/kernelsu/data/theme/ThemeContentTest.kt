package me.weishu.kernelsu.data.theme

import android.app.Application
import android.content.Context
import java.io.File
import kotlinx.coroutines.runBlocking
import me.weishu.kernelsu.R
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ThemeContentTest {
    private lateinit var context: Context
    private fun font() = javaClass.getResourceAsStream("/theme-test.ttf")!!.use { it.readBytes() }
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().clear().commit()
        ThemeResolver.invalidate()
        ThemeTextRuntime.refresh(context)
    }

    @Test fun fontAndTextRoundTripThroughUploadPackage() = runBlocking {
        val spec = ThemeCodec.Spec("content-test", "Content", globalFont = "font.otf",
            textOverrides = mapOf("home_brand_title" to "My phone", "confirm" to "Go"))
        ThemeRepository.install(context, spec, ThemeCodec.Assets(mapOf("font.otf" to font())))
        val exported = ThemeRepository.export(context, spec.id)
        val pkg = ThemeCodec.read(exported)
        assertEquals(spec.textOverrides, pkg.spec.textOverrides)
        assertArrayEquals(font(), pkg.assets.byName(pkg.spec.globalFont))
        assertNotNull(pkg.assets.preview())
        ThemeRepository.install(context, pkg.spec.copy(id = "content-copy"), pkg.assets)
        assertEquals(spec.textOverrides, ThemeRepository.find(context, "content-copy")!!.spec.textOverrides)
    }

    @Test fun modeBadgeImageAndFontSurviveExportReimportAndSameIdClear() = runBlocking {
        val image = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=",
        )
        val original = ThemeCodec.Spec("badge-content", "Badge",
            modeBadge = ThemeCodec.ModeBadgeSpec(prefix = "Root: ", suffix = " /",
                textColor = "#FFFFFFFF", image = "badge.jpg", font = "badge.otf", dim = .45f, blur = 3f))
        ThemeRepository.install(context, original, ThemeCodec.Assets(mapOf("badge.jpg" to image, "badge.otf" to font())))
        val exported = ThemeRepository.export(context, original.id)
        val pkg = ThemeCodec.read(exported)
        assertArrayEquals(image, pkg.assets.byName(pkg.spec.modeBadge?.image))
        assertArrayEquals(font(), pkg.assets.byName(pkg.spec.modeBadge?.font))
        assertEquals(.45f, pkg.spec.modeBadge?.dim)
        assertEquals(3f, pkg.spec.modeBadge?.blur)
        ThemeRepository.install(context, pkg.spec.copy(id = "badge-content-copy"), pkg.assets)
        assertEquals(original.modeBadge?.prefix, ThemeRepository.find(context, "badge-content-copy")!!.spec.modeBadge?.prefix)
        ThemeRepository.install(context, original.copy(modeBadge = original.modeBadge?.copy(image = null, font = null)))
        val cleared = ThemeCodec.read(ThemeRepository.export(context, original.id))
        assertNull(cleared.spec.modeBadge?.image)
        assertNull(cleared.spec.modeBadge?.font)
        assertNull(cleared.assets.byName("mode-badge-image"))
        assertNull(cleared.assets.byName("mode-badge-font"))

        val dimOnly = ThemeCodec.Spec("badge-dim", "Dim only",
            modeBadge = ThemeCodec.ModeBadgeSpec(dim = .55f, blur = 2f))
        val parsed = ThemeCodec.parseSpec(ThemeCodec.toJson(dimOnly))
        assertEquals(.55f, parsed.modeBadge?.dim)
        assertEquals(2f, parsed.modeBadge?.blur)
    }

    @Test fun switchAndSameIdEditReplaceTextAndFontCompletely() = runBlocking {
        val spec = ThemeCodec.Spec("content-switch", "Content", globalFont = ThemeFont.ASSET,
            textOverrides = mapOf("confirm" to "First"))
        ThemeRepository.install(context, spec, ThemeCodec.Assets(mapOf(ThemeFont.ASSET to font())))
        ThemeApplier.apply(context, spec.id).getOrThrow()
        assertNotNull(ThemeResolver.active(context)!!.fontFamily)
        val live = ThemeTextResources(context.resources, live = true)
        assertEquals("First", live.getString(R.string.confirm))
        ThemeRepository.install(context, spec.copy(globalFont = null, textOverrides = mapOf("confirm" to "Second")))
        assertNull(ThemeResolver.active(context)!!.fontFamily)
        assertEquals("Second", live.getString(R.string.confirm))
        ThemeRepository.install(context, ThemeCodec.Spec("plain-theme", "Plain"))
        ThemeApplier.apply(context, "plain-theme").getOrThrow()
        assertEquals(context.getString(R.string.confirm), live.getString(R.string.confirm))
        assertTrue(ThemeResolver.active(context)!!.textOverrides.isEmpty())
        ThemeApplier.restoreDefault(context).getOrThrow()
        assertNull(ThemeResolver.active(context))
        assertTrue(ThemeTextRuntime.replacements.isEmpty())
    }

    @Test fun malformedFontCannotReplaceAnInstalledTheme() = runBlocking {
        val spec = ThemeCodec.Spec("bad-font-test", "Original")
        ThemeRepository.install(context, spec)
        val failure = runCatching {
            ThemeRepository.install(context, spec.copy(name = "Broken", globalFont = "broken.ttf"),
                ThemeCodec.Assets(mapOf("broken.ttf" to ByteArray(100))))
        }
        assertTrue(failure.isFailure)
        assertEquals("Original", ThemeRepository.find(context, spec.id)!!.spec.name)
    }

    @Test fun missingFontAndEscapingPathsAreRejected() {
        val spec = ThemeCodec.Spec("missing-font", "Missing", globalFont = "font.ttf")
        assertTrue(runCatching { ThemeCodec.read(ThemeCodec.write(spec, emptyMap(), null)) }.isFailure)
        assertTrue(runCatching { ThemeCodec.parseSpec(ThemeCodec.toJson(spec.copy(globalFont = "../font.ttf"))) }.isFailure)
    }

    @Test fun placeholdersMustRetainTypesAndArgumentIndexes() {
        assertTrue(ThemeText.compatible("%1\$s has %2\$d", "%2\$d — %1\$s"))
        assertFalse(ThemeText.compatible("%1\$s", "%1\$d"))
        assertFalse(ThemeText.compatible("%d %s", "%s %d"))
        assertFalse(ThemeText.compatible("%1\$s", "missing"))
        assertFalse(ThemeText.compatible("%1\$s", "%1\$s %q"))
        assertFalse(ThemeText.compatible("Label", "%s"))
    }

    @Test fun formattedResourcesRenderAndLocaleMismatchFallsBack() {
        val source = context.resources
        val id = R.string.theme_editor_text_edit
        val resources = ThemeTextResources(source, mapOf("theme_editor_text_edit" to "Changed %1\$d"))
        assertEquals("Changed 3", resources.getString(id, 3))
        val invalid = ThemeTextResources(source, mapOf("theme_editor_text_edit" to "Wrong %1\$s"))
        assertEquals(source.getString(id, 3), invalid.getString(id, 3))
    }

    @Test fun fontHeaderChecksTableBoundsAndReadLimit() {
        val bytes = font()
        ThemeFont.validateHeader(bytes)
        bytes[20] = 0x7f
        assertTrue(runCatching { ThemeFont.validateHeader(bytes) }.isFailure)
        assertTrue(runCatching { ThemeFont.read(ByteArray(ThemeFont.MAX_BYTES + 1).inputStream()) }.isFailure)
    }

    @Test fun catalogContainsHomeAndButtonTextAndDefaultIgnoresOverrides() {
        val entries = ThemeText.catalog(context)
        assertTrue(entries.any { it.key == "home_brand_title" })
        assertTrue(entries.any { it.key == "confirm" })
        val source = context.resources
        val changed = ThemeTextResources(source, mapOf("confirm" to "Custom"))
        assertEquals(source, ThemeText.originalResources(changed))
    }

    @Test fun wordingCannotChangeLinkTargetsOrNonEditableResources() {
        val source = context.resources
        val replacements = mapOf("home_learn_kernelsu_url" to "https://example.invalid")
        assertTrue(runCatching { ThemeText.validate(context, replacements) }.isFailure)
        val changed = ThemeTextResources(source, replacements)
        assertEquals(source.getString(R.string.home_learn_kernelsu_url), changed.getString(R.string.home_learn_kernelsu_url))
        assertFalse(ThemeText.catalog(context).any { it.key == "home_learn_kernelsu_url" })
        assertTrue(runCatching { ThemeText.validate(context, mapOf("hma_oss_title" to "Changed")) }.isFailure)
    }

    @Test fun exportRejectsPackagesThatOtherClientsCannotImport() {
        val bytes = ByteArray(9 * 1024 * 1024).also { java.util.Random(42).nextBytes(it) }
        val result = runCatching {
            ThemeCodec.write(ThemeCodec.Spec("too-large", "Large"),
                mapOf("one.jpg" to bytes, "two.jpg" to bytes, "three.jpg" to bytes), null)
        }
        assertTrue(result.exceptionOrNull() is ThemeCodec.InvalidTheme)
    }
}
