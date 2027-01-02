package me.weishu.kernelsu.ui.webui

import android.content.Context
import android.widget.FrameLayout
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private class TrackingWebView(context: Context) : WebView(context) {
    var destroyed = false

    override fun destroy() {
        destroyed = true
        super.destroy()
    }
}

@RunWith(AndroidJUnit4::class)
class WebUIStateInstrumentedTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun rendererExitDestroysFailedWebViewAndIgnoresLateCallbacks() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val activity = composeRule.activity
        lateinit var state: WebUIState
        lateinit var container: FrameLayout
        lateinit var failedView: TrackingWebView
        lateinit var replacementView: TrackingWebView

        instrumentation.runOnMainSync {
            state = WebUIState()
            container = FrameLayout(activity)
            failedView = TrackingWebView(activity)
            container.addView(failedView)
            activity.setContentView(container)
            state.webView = failedView

            state.onRendererGone(failedView, "renderer exited")
        }

        assertTrue(failedView.destroyed)
        assertNull(state.webView)
        assertEquals(0, container.childCount)
        assertEquals(WebUIEvent.Error("renderer exited"), state.uiEvent)

        instrumentation.runOnMainSync {
            replacementView = TrackingWebView(activity)
            container.addView(replacementView)
            state.webView = replacementView
            state.onRendererGone(failedView, "late duplicate callback")
        }

        assertSame(replacementView, state.webView)
        assertEquals(WebUIEvent.Error("renderer exited"), state.uiEvent)
        assertFalse(replacementView.destroyed)

        instrumentation.runOnMainSync { state.dispose(activity) }
        assertTrue(replacementView.destroyed)
        assertNull(state.webView)
    }
}
