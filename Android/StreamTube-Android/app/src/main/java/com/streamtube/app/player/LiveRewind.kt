package com.streamtube.app.player

import android.net.Uri
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistParserFactory
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParserFactory
import androidx.media3.exoplayer.upstream.ParsingLoadable
import com.streamtube.app.data.innertube.InnerTube
import com.streamtube.app.data.innertube.J
import com.streamtube.app.data.net.Http
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.put
import okhttp3.Request
import java.io.InputStream
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Lets a live stream be rewound for hours. YouTube's HLS playlists list only the last 30 seconds or
 * so, but the older segments are still served, numbered one after the other. The DASH manifest of the
 * same stream says which ones there are and exactly how long each is, so they are put back in front of
 * every playlist the player loads. A stream whose owner turned rewinding off has no such list, and
 * plays as it is.
 */
class LiveRewind(private val loadTimeline: () -> SegmentTimeline?) {
    /** Segments [firstSeq], [firstSeq] + 1, ... with their lengths. */
    class SegmentTimeline(val firstSeq: Long, val durationsMs: List<Int>)

    /** The playlist to give the player, and what its segment addresses are relative to (null: unchanged). */
    class Extended(val text: String, val baseUri: String?)

    private val loading = FutureTask<SegmentTimeline?> { runCatching(loadTimeline).getOrNull() }
    private var resolved = false
    private var enabled = false
    private var firstSeq = 0L
    private var totalMs = 0L
    private val durations = ArrayDeque<Int>()
    private val discontinuities = sortedSetOf<Long>()

    /** Starts fetching the timeline, so that it's there when the first playlist is. */
    fun start() = apply { Thread(loading, "live-timeline").start() }

    @Synchronized
    fun extend(playlist: String): Extended {
        val unchanged = Extended(playlist, null)
        val tail = Tail.parse(playlist) ?: return unchanged
        if (!resolved) {
            // Only before the first playlist: the player ignores one that starts earlier than the last.
            resolved = true
            val t = runCatching { loading.get(WAIT_MS, TimeUnit.MILLISECONDS) }.getOrNull()
            if (t != null && t.durationsMs.sumOf { it.toLong() } >= MIN_WINDOW_MS) {
                enabled = true
                firstSeq = t.firstSeq
                durations.addAll(t.durationsMs)
                totalMs = t.durationsMs.sumOf { it.toLong() }
            }
        }
        if (!enabled) return unchanged
        remember(tail)
        if (tail.firstSeq <= firstSeq) return unchanged

        val end = (tail.firstSeq - firstSeq).toInt()
        val inFront = discontinuities.subSet(firstSeq, tail.firstSeq)
        val out = StringBuilder(playlist.length + end * 40)
        for (line in tail.header) {
            out.append(
                when {
                    line.startsWith(MEDIA_SEQUENCE) -> "$MEDIA_SEQUENCE$firstSeq"
                    // Keeps each segment's discontinuity number the same from one playlist to the next.
                    line.startsWith(DISCONTINUITY_SEQUENCE) ->
                        DISCONTINUITY_SEQUENCE + ((line.substringAfter(':').trim().toLongOrNull() ?: 0) - inFront.size).coerceAtLeast(0)
                    else -> line
                }
            ).append('\n')
        }
        for (i in 0 until end) {
            val seq = firstSeq + i
            if (seq in inFront) out.append(DISCONTINUITY).append('\n')
            val ms = durations[i]
            out.append(EXTINF).append(ms / 1000).append('.').append((ms % 1000).toString().padStart(3, '0')).append(",\n")
                .append("sq/").append(seq).append(tail.file).append('\n')
        }
        // The first date in the playlist belongs to the tail; the player counts back from it.
        for (line in tail.body) out.append(line).append('\n')
        return Extended(out.toString(), tail.base + "/")
    }

    /** Adds the playlist's new segments to the ones known so far, and drops those over the limit. */
    private fun remember(tail: Tail) {
        val next = firstSeq + durations.size
        if (tail.firstSeq - next > MAX_GAP) {
            // Too much was missed (a long time in the background) to place older segments exactly.
            durations.clear(); discontinuities.clear(); totalMs = 0
            firstSeq = tail.firstSeq
        } else {
            repeat((tail.firstSeq - next).toInt().coerceAtLeast(0)) { add(tail.durationsMs.first()) }
        }
        tail.durationsMs.forEachIndexed { i, ms -> if (tail.firstSeq + i == firstSeq + durations.size) add(ms) }
        discontinuities += tail.discontinuities
        while (totalMs > MAX_WINDOW_MS) { totalMs -= durations.removeFirst(); firstSeq++ }
        discontinuities.headSet(firstSeq).clear()
    }

    private fun add(ms: Int) { durations.addLast(ms); totalMs += ms }

    /** A media playlist as YouTube sends it, taken apart. */
    private class Tail(
        val firstSeq: Long, val durationsMs: List<Int>, val discontinuities: List<Long>,
        val header: List<String>, val body: List<String>, val base: String, val file: String,
    ) {
        companion object {
            private val SEGMENT = Regex("^(https?://.+)/sq/(\\d+)/(?:.*/)?(file/[^/?]+)$")

            /** Null for anything but a playlist of numbered segments. */
            fun parse(text: String): Tail? {
                // Encrypted or fragmented MP4 segments need tags the older ones wouldn't get.
                if (!text.contains(EXTINF) || text.contains("#EXT-X-MAP") || text.contains("#EXT-X-KEY")) return null
                val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
                val firstSeq = lines.firstOrNull { it.startsWith(MEDIA_SEQUENCE) }?.substringAfter(':')?.trim()?.toLongOrNull() ?: return null
                val first = SEGMENT.find(lines.firstOrNull { !it.startsWith("#") } ?: return null) ?: return null
                if (first.groupValues[2].toLongOrNull() != firstSeq) return null
                val durations = mutableListOf<Int>()
                val breaks = mutableListOf<Long>()
                for (l in lines) when {
                    l == DISCONTINUITY -> breaks += firstSeq + durations.size
                    l.startsWith(EXTINF) -> durations += ((l.substringAfter(':').substringBefore(',').toDoubleOrNull() ?: return null) * 1000).roundToInt()
                }
                val split = lines.indexOfFirst { l -> HEADER.none { l.startsWith(it) } }
                if (lines.take(split).none { it.startsWith(MEDIA_SEQUENCE) } || durations.isEmpty()) return null
                return Tail(firstSeq, durations, breaks, lines.take(split), lines.drop(split), first.groupValues[1], "/" + first.groupValues[3])
            }
        }
    }

    /** Hands the player's playlist parser the extended playlists. */
    fun parserFactory(): HlsPlaylistParserFactory = object : HlsPlaylistParserFactory {
        private val default = DefaultHlsPlaylistParserFactory()
        override fun createPlaylistParser() = wrap(default.createPlaylistParser())
        override fun createPlaylistParser(multivariantPlaylist: HlsMultivariantPlaylist, previousMediaPlaylist: HlsMediaPlaylist?) =
            wrap(default.createPlaylistParser(multivariantPlaylist, previousMediaPlaylist))

        private fun wrap(parser: ParsingLoadable.Parser<HlsPlaylist>) = ParsingLoadable.Parser<HlsPlaylist> { uri: Uri, input: InputStream ->
            val e = extend(input.readBytes().decodeToString())
            parser.parse(e.baseUri?.let(Uri::parse) ?: uri, e.text.byteInputStream())
        }
    }

    companion object {
        private const val EXTINF = "#EXTINF:"
        private const val DISCONTINUITY = "#EXT-X-DISCONTINUITY"
        private const val MEDIA_SEQUENCE = "#EXT-X-MEDIA-SEQUENCE:"
        private const val DISCONTINUITY_SEQUENCE = "#EXT-X-DISCONTINUITY-SEQUENCE:"
        private val HEADER = listOf(
            "#EXTM3U", "#EXT-X-VERSION", "#EXT-X-TARGETDURATION", MEDIA_SEQUENCE, DISCONTINUITY_SEQUENCE,
            "#EXT-X-PLAYLIST-TYPE", "#EXT-X-INDEPENDENT-SEGMENTS", "#EXT-X-START", "#EXT-X-SERVER-CONTROL",
        )

        /** Below this there is nothing worth a seek bar. */
        const val MIN_WINDOW_MS = 60_000L
        private const val MAX_WINDOW_MS = 4 * 3_600_000L
        private const val MAX_GAP = 60
        private const val WAIT_MS = 3_000L
        private const val TIMELINE_END = "</SegmentTimeline>"
        private val LIST = Regex("<SegmentList[^>]*\\bstartNumber=\"(\\d+)\"[^>]*\\btimescale=\"(\\d+)\"")
        private val DURATION = Regex("<S [^>]*?\\bd=\"(\\d+)\"")

        fun forStream(videoId: String, dashUrl: String?) =
            LiveRewind { (dashUrl ?: findDashUrl(videoId))?.let(::fetchTimeline) }.start()

        /** The extractor gets no DASH manifest for live streams; YouTube's Android app does. */
        private fun findDashUrl(videoId: String): String? = runBlocking {
            J.s(InnerTube.call("player", InnerTube.Client.ANDROID) { put("videoId", videoId) }, "/streamingData/dashManifestUrl")
        }

        /** The timeline is at the top of a manifest of about 1 MB, so the rest isn't read. */
        private fun fetchTimeline(url: String): SegmentTimeline? {
            val request = Request.Builder().url(url).header("User-Agent", Http.BROWSER_UA).build()
            return Http.streamClient.newCall(request).execute().use { res ->
                if (!res.isSuccessful) return null
                val top = StringBuilder()
                res.body.charStream().let { r ->
                    val buf = CharArray(16_384)
                    while (top.length < 2_000_000) {
                        val n = r.read(buf)
                        if (n < 0) break
                        val from = (top.length - TIMELINE_END.length).coerceAtLeast(0)
                        top.append(buf, 0, n)
                        if (top.indexOf(TIMELINE_END, from) >= 0) break
                    }
                }
                parseTimeline(top.toString())
            }
        }

        fun parseTimeline(manifest: String): SegmentTimeline? {
            val list = LIST.find(manifest) ?: return null
            val scale = list.groupValues[2].toLong().takeIf { it > 0 } ?: return null
            val end = manifest.indexOf(TIMELINE_END, list.range.last).takeIf { it >= 0 } ?: return null
            val durations = DURATION.findAll(manifest.substring(list.range.last, end)).map { (it.groupValues[1].toLong() * 1000 / scale).toInt() }.toList()
            return SegmentTimeline(list.groupValues[1].toLong(), durations)
        }
    }
}
