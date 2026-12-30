package com.streamtube.app

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.streamtube.app.player.MediaSources
import com.streamtube.app.player.pickSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
class PlaybackTest {
    @Test fun picksTheBestSizeWithinTheChosenQuality() {
        val landscape = listOf(1920 to 1080, 1280 to 720, 640 to 360)
        assertEquals(1280 to 720, pickSize(720, landscape))
        assertEquals(640 to 360, pickSize(480, landscape))
        assertEquals("nothing that small: the smallest", 640 to 360, pickSize(144, landscape))
        assertEquals("a tall video's quality is its width", 720 to 1280, pickSize(720, listOf(1080 to 1920, 720 to 1280)))
        assertNull(pickSize(720, listOf(0 to 0)))
    }

    private fun delay(error: IOException, count: Int): Long {
        val spec = DataSpec(Uri.parse("https://example.com/v"))
        return MediaSources.errorPolicy.getRetryDelayMsFor(
            LoadErrorHandlingPolicy.LoadErrorInfo(LoadEventInfo(1, spec, 0), MediaLoadData(C.DATA_TYPE_MEDIA), error, count),
        )
    }

    @Test fun refusedAddressesAreGivenUpAndLostNetworksRiddenOut() {
        val spec = DataSpec(Uri.parse("https://example.com/v"))
        val refused = HttpDataSource.InvalidResponseCodeException(403, null, null, emptyMap(), spec, ByteArray(0))
        assertTrue(delay(refused, 1) in 1..1000)
        assertEquals(C.TIME_UNSET, delay(refused, 2))
        assertTrue(delay(IOException("no network"), 5) > 0)
        assertEquals(6, MediaSources.errorPolicy.getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA))
    }
}
