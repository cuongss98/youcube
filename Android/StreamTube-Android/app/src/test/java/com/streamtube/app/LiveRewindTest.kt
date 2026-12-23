package com.streamtube.app

import com.streamtube.app.player.LiveRewind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rewinding a live stream: older segments put back in front of YouTube's 30-second playlists. */
class LiveRewindTest {
    private val base = "https://rr1.googlevideo.com/videoplayback/id/abc.1/itag/91/sig/x%3D/playlist/index.m3u8"

    private fun playlist(first: Long, count: Int = 6, discontinuitySeq: Int = 7, breakAt: Long? = null) = buildString {
        append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:5\n#EXT-X-MEDIA-SEQUENCE:$first\n")
        append("#EXT-X-DISCONTINUITY-SEQUENCE:$discontinuitySeq\n#EXT-X-PROGRAM-DATE-TIME:2026-12-23T08:29:00.145+00:00\n")
        for (s in first until first + count) {
            if (s == breakAt) append("#EXT-X-DISCONTINUITY\n")
            append("#EXTINF:5.0,\n$base/sq/$s/goap/lmt%3D9807/dur/5.000/file/seg.ts\n")
        }
    }

    private fun rewind(first: Long, count: Int, ms: Int = 5000) =
        LiveRewind { LiveRewind.SegmentTimeline(first, List(count) { ms }) }.start()

    private fun tag(text: String, name: String) = text.lines().first { it.startsWith("#$name:") }.substringAfter(':')
    private fun segments(text: String) = text.lines().filter { it.isNotEmpty() && !it.startsWith("#") }

    @Test fun olderSegmentsGoInFront() {
        val e = rewind(1000, 100, 4933).extend(playlist(1100))
        assertEquals("$base/", e.baseUri)
        assertEquals("1000", tag(e.text, "EXT-X-MEDIA-SEQUENCE"))
        val s = segments(e.text)
        assertEquals(106, s.size)
        assertEquals("sq/1000/file/seg.ts", s.first())
        assertEquals("sq/1099/file/seg.ts", s[99])
        assertEquals("$base/sq/1100/goap/lmt%3D9807/dur/5.000/file/seg.ts", s[100])
        assertTrue(e.text.contains("#EXTINF:4.933,\nsq/1000/"))
        // The date still belongs to the segment it came with.
        assertTrue(e.text.indexOf("PROGRAM-DATE-TIME") > e.text.indexOf("sq/1099/"))
    }

    @Test fun theWindowGrowsThenSlides() {
        val r = rewind(0, 2870)
        assertEquals("0", tag(r.extend(playlist(2870, 4)).text, "EXT-X-MEDIA-SEQUENCE"))
        val later = r.extend(playlist(2880))
        // Four hours of five-second segments is 2880 of them.
        assertEquals("6", tag(later.text, "EXT-X-MEDIA-SEQUENCE"))
        assertEquals(2880, segments(later.text).size)
    }

    @Test fun discontinuitiesKeepTheirNumbers() {
        val r = rewind(1000, 100)
        assertEquals("7", tag(r.extend(playlist(1100, breakAt = 1102)).text, "EXT-X-DISCONTINUITY-SEQUENCE"))
        // The break has left YouTube's playlist, which now counts it.
        val e = r.extend(playlist(1106, discontinuitySeq = 8))
        assertEquals("7", tag(e.text, "EXT-X-DISCONTINUITY-SEQUENCE"))
        assertTrue(e.text.contains("#EXT-X-DISCONTINUITY\n#EXTINF:5.000,\nsq/1102/"))
    }

    @Test fun aLongAbsenceStartsOver() {
        val r = rewind(1000, 100)
        r.extend(playlist(1100))
        val e = r.extend(playlist(5000))
        assertNull(e.baseUri)
        assertEquals("5000", tag(e.text, "EXT-X-MEDIA-SEQUENCE"))
    }

    @Test fun streamsWithoutRewindingStayAsTheyAre() {
        val text = playlist(1100)
        for (r in listOf(rewind(1097, 3), LiveRewind { null }.start(), LiveRewind { error("offline") }.start())) {
            assertEquals(text, r.extend(text).text)
            assertEquals(playlist(1160), r.extend(playlist(1160)).text)
        }
        // The list of qualities, and segments that need an init segment.
        val master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nhttps://a/b.m3u8\n"
        assertEquals(master, rewind(1000, 100).extend(master).text)
        assertFalse(rewind(1000, 100).extend("$text#EXT-X-MAP:URI=\"i\"\n").text.contains("sq/1000/"))
    }

    @Test fun readsTheTimelineOfAManifest() {
        val t = LiveRewind.parseTimeline(
            """<MPD><Period start="PT9S"><SegmentList presentationTimeOffset="9000" startNumber="48" timescale="1000"><SegmentTimeline>""" +
                """<S d="5000"/><S d="4933" yt:cuepointDuration="180100"/></SegmentTimeline></SegmentList><S d="1"/>""",
        )!!
        assertEquals(48L, t.firstSeq)
        assertEquals(listOf(5000, 4933), t.durationsMs)
        assertNull(LiveRewind.parseTimeline("<html>"))
    }
}
