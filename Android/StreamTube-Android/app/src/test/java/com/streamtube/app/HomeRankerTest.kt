package com.streamtube.app

import com.streamtube.app.data.Candidate
import com.streamtube.app.data.HomeRanker
import com.streamtube.app.data.Opinions
import com.streamtube.app.data.Rejected
import com.streamtube.app.data.SeenOnHome
import com.streamtube.app.data.Taste
import com.streamtube.app.data.db.HistoryEntry
import com.streamtube.app.data.model.VideoItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Home's order: what counts as liking a video, and how a page is kept varied. */
class HomeRankerTest {
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    private fun watched(id: String, title: String, channel: String, posSec: Long, daysAgo: Int = 1, times: Int = 1) =
        HistoryEntry(id, title, channel, "", "", 600, now - daysAgo * day, posSec * 1000, times)

    private fun video(id: String, title: String, channel: String, live: Boolean = false) =
        VideoItem(id, title, channelName = channel, viewCount = 10_000, isLive = live)

    private fun taste(history: List<HistoryEntry>, opinions: Opinions = Opinions(), subs: Set<String> = emptySet()) =
        Taste(history, emptyList(), opinions, subs, now)

    private fun ranker(t: Taste, seen: (String) -> Double = { 0.0 }) = HomeRanker(t, Random(1), now, seen)

    private fun candidates(vararg v: VideoItem) = v.map { Candidate(it).apply { support = 0.5 } }

    @Test fun watchingCountsByHowMuchAndHowRecently() {
        val t = taste(emptyList())
        val all = t.weight(watched("a", "", "", 0))
        val half = t.weight(watched("a", "", "", 300))
        val left = t.weight(watched("a", "", "", 8))
        val old = t.weight(watched("a", "", "", 0, daysAgo = 60))
        assertTrue("$all $half $left", all > half && half > left * 5)
        assertTrue(all > old * 2)
        assertTrue(Taste.bounced(watched("a", "", "", 8)) && !Taste.bounced(watched("a", "", "", 0)))
    }

    @Test fun everyInterestFindsItsVideosAndRejectedSubjectsSink() {
        val history = listOf(
            watched("1", "Học nấu phở bò Hà Nội", "Bếp", 0), watched("2", "Cách nấu phở gà ngon", "Bếp", 0),
            watched("3", "Kotlin coroutines tutorial", "Dev", 0), watched("4", "Kotlin flow tutorial for Android", "Dev", 0),
            watched("5", "東京の観光スポット", "旅", 0),
        )
        val list = listOf(
            video("pho", "Bí quyết nấu phở", "A"), video("kt", "Kotlin tutorial 2026", "B"), video("jp", "東京観光ガイド", "C"),
            video("other", "Football highlights", "D"), video("prank", "Crazy prank compilation", "E"),
        )
        val s = taste(history, Opinions(rejected = listOf(Rejected("X", "Funny prank compilation")))).topics(list)
        for (id in listOf("pho", "kt", "jp")) assertTrue("$id $s", s.getValue(id) > 0.1)
        assertEquals(0.0, s.getValue("other"), 1e-9)
        assertTrue("$s", s.getValue("prank") < -0.3)
    }

    @Test fun oneChannelDoesNotFillThePage() {
        val t = taste(List(10) { watched("h$it", "Episode $it", "Big", 0) })
        val big = Array(12) { video("b$it", "Topic${'a' + it} story${'a' + it}", "Big") }
        val rest = Array(12) { video("r$it", "Subject${'a' + it} tale${'a' + it}", "Ch$it") }
        val page = ranker(t).page(candidates(*big, *rest), 12)
        assertEquals(12, page.distinct().size)
        assertTrue(page.first().channelName == "Big")
        assertTrue("${page.map { it.channelName }}", page.count { it.channelName == "Big" } in 2..5)
        assertTrue(page.zipWithNext().none { (a, b) -> a.channelName == b.channelName })
        // With nothing else to show, nothing is held back.
        assertEquals(12, ranker(t).page(candidates(*big), 12).size)
    }

    @Test fun seenRejectedAndDislikedGiveWay() {
        val t = taste(
            listOf(watched("bad", "Some clip", "Disliked", 0)),
            Opinions(disliked = setOf("bad"), rejected = listOf(Rejected("Turned down", "x"))),
            subs = setOf("Followed"),
        )
        val order = ranker(t) { if (it == "seen") 3.0 else 0.0 }.score(
            candidates(video("seen", "aa bb", "New"), video("d", "cc dd", "Disliked"), video("t", "ee ff", "Turned down"), video("n", "gg hh", "New"), video("s", "ii jj", "Followed")),
        ).map { it.first.video.id }
        assertEquals(listOf("s", "n"), order.take(2))
    }

    @Test fun seenVideosFadeAndAreKeptOnDisk() {
        val f = java.io.File.createTempFile("seen", ".txt").apply { delete() }
        val at = System.currentTimeMillis()
        val a = SeenOnHome(f, CoroutineScope(Dispatchers.IO))
        a.add(listOf("x", "y"), at); a.add(listOf("x"), at)
        assertEquals(2.0, a.weight("x", at), 1e-6)
        assertEquals(1.0, a.weight("x", at + 2 * day), 1e-6)
        val end = System.currentTimeMillis() + 8_000
        while (!f.exists() && System.currentTimeMillis() < end) Thread.sleep(50)
        Thread.sleep(100)
        val b = SeenOnHome(f, CoroutineScope(Dispatchers.IO))
        assertEquals(2.0, b.weight("x", at), 1e-6)
        assertEquals(0.0, b.weight("z", at), 1e-6)
        f.delete()
    }
}
