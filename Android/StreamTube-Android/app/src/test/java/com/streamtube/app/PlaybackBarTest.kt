package com.streamtube.app

import android.graphics.Rect
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.streamtube.app.data.model.VideoItem
import com.streamtube.app.data.prefs.AppSettings
import com.streamtube.app.ui.AppActions
import com.streamtube.app.ui.LocalActions
import com.streamtube.app.ui.LocalContainer
import com.streamtube.app.ui.LocalSettings
import com.streamtube.app.ui.screens.watch.PlayerSheet
import com.streamtube.app.ui.screens.watch.PlayerSheetState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The seek bar sits right under the picture, and over it only in fullscreen. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-port-420dpi")
class PlaybackBarTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val c get() = ApplicationProvider.getApplicationContext<StreamTubeApp>().container

    @After fun stop() = c.player.stop()

    // Nothing here is tapped, so no action is ever called.
    private val noActions = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AppActions::class.java)) { _, _, _ -> null } as AppActions

    private fun bounds(name: String) = compose.onNode(hasContentDescription(name)).fetchSemanticsNode().boundsInRoot

    @Test fun barIsBelowTheVideo() {
        val sheet = PlayerSheetState()
        var video = Rect()
        compose.runOnUiThread { c.player.play(VideoItem("00000000000", "Test")) }
        compose.setContent {
            CompositionLocalProvider(LocalContainer provides c, LocalSettings provides AppSettings(), LocalActions provides noActions) {
                PlayerSheet(c.player, sheet, 0.dp, onDownload = {}, onSave = {}, onClosed = {}, onPipRectChanged = { r -> r?.let { video = it } })
            }
        }
        compose.waitForIdle()
        assertTrue("$video", video.height() > 0)
        assertEquals(video.bottom.toFloat(), bounds("Seek bar").top, 1.5f)
        assertTrue(bounds("Fullscreen").top >= bounds("Seek bar").bottom - 1f)

        compose.runOnIdle { sheet.fullscreen = true }
        val upright = video
        compose.waitUntil(10_000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
            compose.mainClock.advanceTimeBy(100)
            video.height() > upright.height()
        }
        val bar = bounds("Seek bar")
        assertTrue("$bar in $video", bar.top > video.top && bar.bottom <= video.bottom)
    }
}
