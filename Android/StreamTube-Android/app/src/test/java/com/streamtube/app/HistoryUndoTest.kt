package com.streamtube.app

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.core.app.ApplicationProvider
import com.streamtube.app.data.db.HistoryEntry
import com.streamtube.app.data.model.VideoItem
import com.streamtube.app.ui.AppActions
import com.streamtube.app.ui.LocalActions
import com.streamtube.app.ui.LocalContainer
import com.streamtube.app.ui.LocalSettings
import com.streamtube.app.ui.screens.library.HistoryScreen
import com.streamtube.app.ui.theme.StreamTubeTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Removing videos from the watch history, and taking it back. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-port-night-420dpi")
class HistoryUndoTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val c get() = ApplicationProvider.getApplicationContext<StreamTubeApp>().container
    private val toasts = mutableListOf<String>()
    private var undo: (() -> Unit)? = null
    private val shown = mutableStateOf(true)

    private val actions = object : AppActions {
        override fun toast(message: String, actionLabel: String?, action: (() -> Unit)?) {
            toasts += message
            undo = action
        }
        override fun playVideo(video: VideoItem, queue: List<VideoItem>?, queueTitle: String?, startMs: Long?) = Unit
        override fun playOffline(video: VideoItem, uri: Uri) = Unit
        override fun openShort(video: VideoItem, list: List<VideoItem>) = Unit
        override fun openChannel(url: String, name: String?) = Unit
        override fun openPlaylist(url: String) = Unit
        override fun openLocalPlaylist(id: Long) = Unit
        override fun openSearch(query: String?) = Unit
        override fun openSettings(category: String?) = Unit
        override fun openHistory() = Unit
        override fun openAccount() = Unit
        override fun openDownloads() = Unit
        override fun openSubscriptionsManager() = Unit
        override fun showVideoMenu(video: VideoItem, playlistId: Long?, fromHistory: Boolean) = Unit
        override fun share(title: String, url: String) = Unit
        override fun openUrl(url: String) = Unit
        override fun back() = Unit
        override fun handleLink(url: String) = false
    }

    private fun ids() = runBlocking { c.db.history().recent(50).map { it.videoId } }

    /** Lets the database, its flows and the animations catch up. */
    private fun settle(ms: Long = 1_200) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            compose.mainClock.advanceTimeBy(50)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        compose.waitForIdle()
    }

    @Before fun open() {
        warmUpNativeGraphics()
        runBlocking {
            c.db.history().clear()
            listOf("a", "b", "c").forEachIndexed { i, id ->
                c.db.history().upsert(HistoryEntry(id, "Video $id", "Channel", "", "", 100, watchedAt = System.currentTimeMillis() - i * 1000, positionMs = 40_000))
            }
        }
        compose.setContent {
            val s by c.settings.settings.collectAsState()
            StreamTubeTheme(s) {
                CompositionLocalProvider(LocalContainer provides c, LocalSettings provides s, LocalActions provides actions) {
                    if (shown.value) HistoryScreen()
                }
            }
        }
        settle()
    }

    private fun swipeAway(id: String) {
        compose.onNode(hasText("Video $id")).performTouchInput { swipeLeft(startX = right, endX = left - 600f, durationMillis = 150) }
        settle()
    }

    @Test fun undoBringsASwipedVideoBackForGood() {
        swipeAway("b")
        assertEquals(listOf("a", "c"), ids())
        assertEquals(1, toasts.size)
        undo!!.invoke()
        settle()
        assertEquals(listOf("a", "b", "c"), ids())
        // The row is back in place, not still swiped aside and removed once more.
        assertEquals(1, toasts.size)
        compose.onNode(hasText("Video b")).assertExists()
        assertEquals(40_000L, runBlocking { c.db.history().get("b")!!.positionMs })
        // And it can be removed again.
        swipeAway("b")
        assertEquals(listOf("a", "c"), ids())
    }

    @Test fun undoWorksAfterLeavingTheScreen() {
        swipeAway("a")
        compose.runOnIdle { shown.value = false }
        settle(200)
        undo!!.invoke()
        settle()
        assertEquals(listOf("a", "b", "c"), ids())
    }

    @Test fun clearingEverythingCanBeUndone() {
        compose.onNode(hasContentDescription("History options")).performClick()
        settle(400)
        compose.onNode(hasText("Clear all watch history")).performClick()
        settle(400)
        compose.onNode(hasText("Clear")).performClick()
        settle()
        assertEquals(emptyList<String>(), ids())
        assertNotNull("Clearing the history offers Undo", undo)
        undo!!.invoke()
        settle()
        assertEquals(listOf("a", "b", "c"), ids())
    }
}
