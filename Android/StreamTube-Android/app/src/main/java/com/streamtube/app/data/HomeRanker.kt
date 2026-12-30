package com.streamtube.app.data

import com.streamtube.app.data.db.HistoryEntry
import com.streamtube.app.data.model.VideoItem
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tanh
import kotlin.random.Random

/** A video the user turned down ("Not interested"): its channel and title say what to show less of. */
data class Rejected(val channel: String, val title: String) {
    fun encode() = "$channel\n$title"

    companion object {
        fun decode(s: String) = Rejected(s.substringBefore('\n'), s.substringAfter('\n', ""))
    }
}

/** What the user said about videos, next to what they watched. */
class Opinions(val disliked: Set<String> = emptySet(), val rejected: List<Rejected> = emptyList())

/** A video Home could show, and how strongly its sources (related videos, the account, searches) suggest it. */
internal class Candidate(val video: VideoItem) {
    var support = 0.0
}

/**
 * What the user likes, learned from the watch history: how much of each video they watched, how
 * long ago, what they liked and turned down. Everything stays on the device.
 */
internal class Taste(
    history: List<HistoryEntry>,
    liked: List<VideoItem>,
    private val opinions: Opinions,
    subscribed: Set<String>,
    private val now: Long,
) {
    private class Doc(val terms: Set<String>, val weight: Double)

    private val subscribed = subscribed.mapTo(HashSet()) { it.lowercase() }
    private val likedIds = liked.mapTo(HashSet()) { it.id }
    private val docs: List<Doc>
    private val rejectedDocs = opinions.rejected.map { Doc(terms(it.title), 1.0) } +
        history.filter { it.videoId in opinions.disliked }.map { Doc(terms(it.title), 1.0) }
    private val channels = HashMap<String, Double>()

    init {
        val known = history.mapTo(HashSet()) { it.videoId }
        docs = history.map { Doc(terms(it.title), weight(it)) } +
            liked.filter { it.id !in known }.map { Doc(terms(it.title), 0.5) }
        for (h in history) channels.merge(key(h.channelName, h.channelUrl), if (h.videoId in opinions.disliked) -1.0 else weight(h), Double::plus)
        for (v in liked) if (v.id !in known) channels.merge(key(v.channelName, v.channelUrl), 0.5, Double::plus)
        for (r in opinions.rejected) channels.merge(r.channel.lowercase(), -0.8, Double::plus)
    }

    /** How much watching [h] says about the user, 0..~2: how far they got, how often and how long ago. */
    fun weight(h: HistoryEntry): Double {
        if (h.videoId in opinions.disliked) return 0.0
        val days = (now - h.watchedAt).coerceAtLeast(0) / DAY
        val recency = 0.25 + 0.75 * 0.5.pow(days / 10)
        val again = 1 + 0.25 * (h.watchCount - 1).coerceIn(0, 3)
        return (engagement(h) * again + if (h.videoId in likedIds) 0.5 else 0.0) * recency
    }

    /** -1..1: how the user feels about this channel. */
    fun channel(v: VideoItem): Double {
        val k = key(v.channelName, v.channelUrl)
        return tanh((channels[k] ?: 0.0) / 1.5 + if (v.channelName.lowercase() in subscribed) 0.5 else 0.0)
    }

    /**
     * For each video, how close its title is to what the user watches, less how close it is to what
     * they turned down. It is compared with the few most similar watched videos and not with all of
     * them at once, so someone with several interests gets each of them.
     */
    fun topics(videos: List<VideoItem>): Map<String, Double> {
        val texts = videos.associate { it.id to terms(it.title) }
        val count = HashMap<String, Int>()
        val all = docs.map { it.terms } + rejectedDocs.map { it.terms } + texts.values
        for (t in all) for (w in t) count.merge(w, 1, Int::plus)
        // Words that are everywhere ("official", "the", "của") say little; rare ones say a lot.
        fun idf(w: String) = ln(1 + all.size / (1.0 + (count[w] ?: 0)))
        fun norm(t: Set<String>) = sqrt(t.sumOf { idf(it).pow(2) }).coerceAtLeast(1e-6)
        fun closest(index: Map<String, List<Int>>, norms: DoubleArray, from: List<Doc>, terms: Set<String>, k: Int): Double {
            val dots = HashMap<Int, Double>()
            for (w in terms) index[w]?.let { hits -> val x = idf(w).pow(2); for (i in hits) dots.merge(i, x, Double::plus) }
            if (dots.isEmpty()) return 0.0
            val n = norm(terms)
            return dots.map { (i, d) -> d / (n * norms[i]) * from[i].weight }.sortedDescending().take(k).sum() / k
        }
        fun index(from: List<Doc>): Map<String, List<Int>> {
            val m = HashMap<String, MutableList<Int>>()
            from.forEachIndexed { i, d -> for (w in d.terms) m.getOrPut(w) { ArrayList() } += i }
            return m
        }
        val good = index(docs); val goodNorms = DoubleArray(docs.size) { norm(docs[it].terms) }
        val bad = index(rejectedDocs); val badNorms = DoubleArray(rejectedDocs.size) { norm(rejectedDocs[it].terms) }
        return texts.mapValues { (_, t) ->
            (closest(good, goodNorms, docs, t, 3) * 3).coerceAtMost(1.0) - (closest(bad, badNorms, rejectedDocs, t, 1) * 2).coerceAtMost(1.0)
        }
    }

    companion object {
        private const val DAY = 86_400_000.0

        /** The share of a video the user watched, as a sign of interest: left at once counts for almost nothing. */
        fun engagement(h: HistoryEntry): Double {
            // Watched to the end (the saved position is cleared), or taken from the account's history.
            if (h.positionMs <= 0 || h.durationSec <= 0) return 0.8
            if (bounced(h)) return 0.05
            // Twenty minutes of a long video say as much as the end of a short one.
            return (0.3 + 0.7 * maxOf(h.positionMs / (h.durationSec * 1000.0), h.positionMs / 1_200_000.0)).coerceAtMost(1.0)
        }

        /** Opened and left again within half a minute, with most of the video still to go. */
        fun bounced(h: HistoryEntry) = h.positionMs in 1..30_000 && h.positionMs < h.durationSec * 1000 * 0.25

        fun key(channelName: String, channelUrl: String) = channelName.ifBlank { channelUrl }.lowercase()

        /** The words of a title and their neighbouring pairs; scripts without spaces are cut into pairs of characters. */
        fun terms(title: String): Set<String> {
            val words = title.lowercase().split(NOT_WORD).filter { w -> w.length > 1 && w.any { !it.isDigit() } }
            val out = HashSet<String>()
            for (w in words) if (w.any(::unspaced)) out += w.windowed(2) else out += w
            words.zipWithNext { a, b -> out += "$a $b" }
            return out
        }

        private val NOT_WORD = Regex("[^\\p{L}\\p{M}\\p{N}]+")
        private fun unspaced(c: Char) = c in '\u0E00'..'\u0EFF' || c in '\u3040'..'\u30FF' || c in '\u3400'..'\u9FFF'
    }
}

/** Orders candidates the way YouTube's Home does: score each one, then keep the page varied. */
internal class HomeRanker(private val taste: Taste, private val random: Random, private val now: Long, private val seen: (String) -> Double) {

    fun score(candidates: List<Candidate>): List<Pair<Candidate, Double>> {
        val topics = taste.topics(candidates.map { it.video })
        return candidates.map { c ->
            val v = c.video
            val popular = if (v.viewCount > 0) (log10(v.viewCount.toDouble()) / 8).coerceAtMost(1.0) else 0.5
            val fresh = v.uploadedAt?.let { exp(-(now - it).coerceAtLeast(0) / (4 * 86_400_000.0)) } ?: 0.0
            c to (1 - exp(-c.support)) +
                0.45 * taste.channel(v) +
                0.6 * (topics[v.id] ?: 0.0) +
                0.2 * popular +
                0.2 * fresh -
                // Shown before and not opened: let something else have the place.
                0.25 * seen(v.id) +
                // A little chance, so that a refresh brings a different page.
                0.12 * random.nextDouble()
        }.sortedByDescending { it.second }
    }

    /**
     * Picks [count] videos, best first, holding back a channel or a subject that was just shown.
     * Every [EXPLORE]th place goes to a channel the user doesn't know yet.
     */
    fun page(candidates: List<Candidate>, count: Int): List<VideoItem> {
        val left = score(candidates).toMutableList()
        val terms = left.associate { it.first.video.id to Taste.terms(it.first.video.title) }
        val out = ArrayList<VideoItem>()
        while (out.size < count && left.isNotEmpty()) {
            val explore = out.size % EXPLORE == EXPLORE - 1
            val near = out.takeLast(10)
            val pick = left.take(80).maxBy { (c, s) ->
                val v = c.video
                val k = Taste.key(v.channelName, v.channelUrl)
                val same = near.count { Taste.key(it.channelName, it.channelUrl) == k }
                val alike = near.takeLast(4).maxOfOrNull { overlap(terms.getValue(v.id), terms.getValue(it.id)) } ?: 0.0
                s - 0.35 * same - (if (near.takeLast(2).any { Taste.key(it.channelName, it.channelUrl) == k }) 0.4 else 0.0) -
                    0.6 * alike - (if (v.isLive && near.any { it.isLive }) 0.5 else 0.0) -
                    (if (explore && taste.channel(v) != 0.0) 0.6 else 0.0)
            }
            left.remove(pick)
            out += pick.first.video
        }
        return out
    }

    private fun overlap(a: Set<String>, b: Set<String>): Double =
        if (a.isEmpty() || b.isEmpty()) 0.0 else a.count { it in b } / minOf(a.size, b.size).toDouble()

    private companion object {
        const val EXPLORE = 7
    }
}
