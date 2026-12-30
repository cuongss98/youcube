package com.streamtube.app.data

import com.streamtube.app.data.account.AccountRepository
import com.streamtube.app.data.db.AppDatabase
import com.streamtube.app.data.db.HistoryEntry
import com.streamtube.app.data.innertube.YouTubeWeb
import com.streamtube.app.data.model.ContentItem
import com.streamtube.app.data.model.VideoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.math.exp
import kotlin.math.pow
import kotlin.random.Random

/**
 * Home's "All" feed, built in YouTube's two steps. First it gathers candidates: the account's own
 * recommendations when signed in, videos related to what was watched, recent searches and new
 * uploads from subscriptions. Then [HomeRanker] scores them against the user's [Taste] and keeps
 * the page varied.
 *
 * Each [first] call starts over with a fresh pick, so pulling to refresh shows new videos;
 * [next] keeps going for as long as there is something related to show.
 */
class PersonalFeed(
    private val db: AppDatabase,
    private val account: AccountRepository,
    private val related: suspend (String) -> List<ContentItem> = { YouTubeWeb.related(it) },
    private val search: suspend (String) -> List<ContentItem>,
    private val random: Random = Random.Default,
    private val opinions: () -> Opinions = { Opinions() },
    private val seen: SeenOnHome? = null,
    /** The user's filters (blocked channels and words, hidden videos), so hidden videos don't take up a page. */
    private val allows: (VideoItem) -> Boolean = { true },
) {
    /** A video whose related videos are worth showing, and how much it counts. */
    private class Seed(val id: String, val weight: Double)

    private val seeds = ArrayDeque<Seed>()
    private val searches = ArrayDeque<String>()
    private val shown = HashSet<String>()
    private val explored = HashSet<String>()
    private val pool = LinkedHashMap<String, Candidate>()
    private var watched: Set<String> = emptySet()
    private var taste = Taste(emptyList(), emptyList(), Opinions(), emptySet(), 0)
    private var accountToken: String? = null
    private var accountDone = true
    private var accountRank = 0
    private val followUps = ArrayList<String>()

    /** Related videos already fetched: a refresh picks anew from them instead of loading them again. */
    private val relatedCache = object : LinkedHashMap<String, Pair<Long, List<VideoItem>>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, List<VideoItem>>>?) = size > 40
    }

    /** The latest watched video when the feed was built: once it changes, the feed is out of date. */
    var builtFrom: String? = null
        private set

    val hasMore: Boolean get() = pool.isNotEmpty() || seeds.isNotEmpty() || searches.isNotEmpty() || !accountDone || followUps.any { it !in explored }

    /** Starts over from what was watched, liked and searched for until now. */
    suspend fun first(): List<ContentItem> {
        seeds.clear(); searches.clear(); shown.clear(); explored.clear(); followUps.clear(); pool.clear()
        val now = System.currentTimeMillis()
        val history = db.history().recent(300)
        val liked = db.playlists().videosList(AppDatabase.LIKED).sortedByDescending { it.addedAt }.take(100).map { it.toVideo() }
        val subs = db.subscriptions().list()
        watched = db.history().ids().first().toHashSet()
        builtFrom = history.firstOrNull()?.videoId
        val said = opinions()
        taste = withContext(Dispatchers.Default) { Taste(history, liked, said, subs.mapTo(HashSet()) { it.name }, now) }

        seeds += pickSeeds(history, liked, said)
        val avatars = subs.associate { it.channelUrl to it.avatar }
        val uploads = if (subs.isEmpty()) emptyList() else db.feed().latest(150)
            .filter { it.uploadedAt > now - 14L * 86_400_000 }.map { it.toVideo(avatars[it.channelUrl]) }
        // A new upload from a subscription is worth most in its first days, and most from a channel the user watches.
        for (v in uploads) add(v, (0.35 + 0.8 * taste.channel(v).coerceAtLeast(0.0)) * exp(-(now - (v.uploadedAt ?: 0)) / (3 * 86_400_000.0)))
        // Following channels but no history yet: what goes with their latest videos.
        if (seeds.size < 3) seeds += uploads.filter { !it.isShort }.distinctBy { it.channelUrl }.take(4).map { Seed(it.id, 0.5) }

        searches += db.misc().recentSearches(8).map { it.query }.let { q -> q.take(1) + q.drop(1).shuffled(random) }
        accountToken = null
        accountRank = 0
        accountDone = !account.signedIn
        return page(first = true)
    }

    suspend fun next(): List<ContentItem> = page(first = false)

    /**
     * Orders YouTube's popular videos for someone who has watched little, best guess first; later
     * pages may follow on from them.
     */
    suspend fun popular(items: List<ContentItem>): List<ContentItem> {
        val videos = items.filterIsInstance<VideoItem>().filter { usable(it) }.distinctBy { it.id }
        // The lists come best first, one from each in turn.
        val list = videos.mapIndexed { i, v -> Candidate(v).apply { support = 1.0 / (1 + i / 20.0) } }
        val out = rank(list, list.size)
        out.forEach { shown += it.id; if (!it.isShort) followUps += it.id }
        return out
    }

    /**
     * The two latest watches lead, as on YouTube, where Home follows at once. The rest is a draw in
     * which videos watched longer, more often, more recently or liked have better chances.
     */
    private fun pickSeeds(history: List<HistoryEntry>, liked: List<VideoItem>, said: Opinions): List<Seed> {
        val fine = history.filter { it.videoId !in said.disliked && !Taste.bounced(it) }.ifEmpty { history.filter { it.videoId !in said.disliked } }
        val watches = fine.filter { !it.isShort }.ifEmpty { fine }
        val latest = watches.take(2)
        val known = watches.mapTo(HashSet()) { it.videoId }
        val rest = watches.drop(2).take(120).map { Triple(it.videoId, Taste.key(it.channelName, it.channelUrl), taste.weight(it)) } +
            liked.filter { it.id !in known }.take(40).map { Triple(it.id, Taste.key(it.channelName, it.channelUrl), 0.4) }
        val perChannel = HashMap<String, Int>()
        latest.forEach { perChannel.merge(Taste.key(it.channelName, it.channelUrl), 1, Int::plus) }
        val drawn = rest.filter { it.third > 0 }.sortedByDescending { random.nextDouble().pow(1 / it.third) }
            // Seeds from one channel lead to the same videos: the others go last.
            .partition { perChannel.merge(it.second, 1, Int::plus)!! <= 2 }.let { (a, b) -> a + b }.take(40)
        return latest.map { Seed(it.videoId, 1.0) } + drawn.map { Seed(it.first, 0.45 + 0.4 * it.third.coerceAtMost(1.0)) }
    }

    private suspend fun page(first: Boolean): List<ContentItem> = coroutineScope {
        // Once the history and searches are used up, keep going from videos this feed showed.
        if (seeds.isEmpty() && searches.isEmpty()) {
            seeds += followUps.filter { it !in explored }.take(12).shuffled(random).take(4).map { Seed(it, 0.4) }
        }
        // Later pages first use up what earlier ones found.
        if (first || pool.size < LOW_POOL) {
            val now = List(minOf(if (first) 6 else 4, seeds.size)) { seeds.removeFirst() }
            explored += now.map { it.id }
            val queries = List(minOf(if (first) 2 else 1, searches.size)) { searches.removeFirst() }
            val accountJob = async {
                if (accountDone) emptyList()
                else runCatching { account.homeFeed(accountToken) }.getOrNull().let { p ->
                    accountToken = p?.continuation
                    if (p == null || p.continuation == null) accountDone = true
                    p?.items.orEmpty()
                }
            }
            val relatedJobs = now.map { s -> s to async { relatedTo(s.id) } }
            val searchJobs = queries.map { q -> async { runCatching { search(q) }.getOrDefault(emptyList()) } }

            // A video that several watched videos lead to adds up, and so rises.
            for ((s, job) in relatedJobs) job.await().forEachIndexed { i, v -> add(v, s.weight / (1 + i / 8.0)) }
            searchJobs.awaitAll().forEach { list -> list.filterIsInstance<VideoItem>().take(12).forEachIndexed { i, v -> add(v, 0.45 / (1 + i / 5.0)) } }
            // YouTube knows the account far better than this app can: its own picks lead.
            accountJob.await().filterIsInstance<VideoItem>().forEach { add(it, 1.8 / (1 + accountRank++ / 40.0)) }
        }

        val (shorts, videos) = pool.values.partition { it.video.isShort }
        val picked = rank(videos, PAGE)
        followUps += picked.map { it.id }
        val out = picked + shorts.sortedByDescending { it.support }.take(SHORTS).map { it.video }
        shown += out.map { it.id }
        out.forEach { pool.remove(it.id) }
        out
    }

    private suspend fun rank(list: List<Candidate>, count: Int): List<VideoItem> {
        val now = System.currentTimeMillis()
        val ranker = HomeRanker(taste, random, now) { seen?.weight(it, now) ?: 0.0 }
        return withContext(Dispatchers.Default) { ranker.page(list, count) }
    }

    private suspend fun relatedTo(id: String): List<VideoItem> {
        relatedCache[id]?.let { (at, list) -> if (System.currentTimeMillis() - at < 30 * 60_000) return list }
        val list = runCatching { related(id) }.getOrDefault(emptyList()).filterIsInstance<VideoItem>()
        if (list.isNotEmpty()) relatedCache[id] = System.currentTimeMillis() to list
        return list
    }

    private fun add(v: VideoItem, support: Double) {
        if (usable(v)) pool.getOrPut(v.id) { Candidate(v) }.support += support
    }

    private fun usable(v: VideoItem) = v.id !in watched && v.id !in shown && !v.isUpcoming && allows(v)

    private companion object {
        const val PAGE = 24
        const val SHORTS = 12
        const val LOW_POOL = 60
    }
}
