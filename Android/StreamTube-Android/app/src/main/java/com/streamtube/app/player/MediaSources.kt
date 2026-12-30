package com.streamtube.app.player

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.streamtube.app.data.model.VideoDetails
import com.streamtube.app.data.net.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream

/** Turns a [VideoDetails] into the best ExoPlayer [MediaSource] for it. */
object MediaSources {
    val dataSourceFactory: DataSource.Factory by lazy {
        OkHttpDataSource.Factory(Http.streamClient).setUserAgent(Http.BROWSER_UA)
    }

    /**
     * Rides out about 15 seconds without a network instead of 3, but gives up quickly on an address
     * YouTube refuses: those have expired, and only fetching the video again helps.
     */
    internal val errorPolicy = object : DefaultLoadErrorHandlingPolicy(6) {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            val code = (loadErrorInfo.exception as? HttpDataSource.InvalidResponseCodeException)?.responseCode
            if (code == 403 || code == 410) return if (loadErrorInfo.errorCount <= 1) 300 else C.TIME_UNSET
            return super.getRetryDelayMsFor(loadErrorInfo)
        }
    }

    private fun dash() = DashMediaSource.Factory(dataSourceFactory).setLoadErrorHandlingPolicy(errorPolicy)
    private fun hls() = HlsMediaSource.Factory(dataSourceFactory).setLoadErrorHandlingPolicy(errorPolicy)

    /**
     * How much media may sit in memory. The player's own limit (about 140 MB) is more than half of
     * what many phones give an app, which 4K video would really use.
     */
    fun bufferBytes(context: Context, share: Int): Int {
        val heapMb = context.getSystemService(ActivityManager::class.java)?.memoryClass ?: 192
        return (heapMb / share).coerceIn(24, 128) * 1024 * 1024
    }

    fun metadata(d: VideoDetails): MediaMetadata = MediaMetadata.Builder()
        .setTitle(d.title)
        .setArtist(d.channelName)
        .setDisplayTitle(d.title)
        .setArtworkUri(Uri.parse(d.thumbnail))
        .setMediaType(if (d.isLive) MediaMetadata.MEDIA_TYPE_VIDEO else MediaMetadata.MEDIA_TYPE_VIDEO)
        .build()

    /** Builds and parses a manifest that can list hundreds of streams and captions: keep it off the main thread. */
    suspend fun build(d: VideoDetails): MediaSource = withContext(Dispatchers.Default) { create(d) }

    private fun create(d: VideoDetails): MediaSource {
        val base = MediaItem.Builder().setMediaId(d.id).setMediaMetadata(metadata(d))

        if (d.isLive) {
            val hls = d.hlsUrl ?: d.dashUrl ?: throw IllegalStateException("This live stream has no playable source")
            val item = base.setUri(hls)
                .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(8_000).build())
                .build()
            return if (d.hlsUrl != null) {
                hls().setPlaylistParserFactory(LiveRewind.forStream(d.id, d.dashUrl).parserFactory())
                    .createMediaSource(item)
            } else dash().createMediaSource(item)
        }

        val video = d.videoStreams.filter { it.hasIndex }
        val audio = d.audioStreams.filter { it.hasIndex }
        if (audio.isNotEmpty() && (video.isNotEmpty() || d.muxedStreams.isEmpty())) {
            val mpd = DashManifest.build(d.durationSec, video, audio, d.captions)
            val uri = Uri.parse("https://www.youtube.com/watch?v=${d.id}")
            val manifest = DashManifestParser().parse(uri, ByteArrayInputStream(mpd.toByteArray()))
            val item = base.setUri(uri).setMimeType(MimeTypes.APPLICATION_MPD).build()
            return dash().createMediaSource(manifest, item)
        }

        // Older or unusual videos: a muxed progressive stream, then YouTube's own manifests.
        d.muxedStreams.maxByOrNull { it.height }?.let { s ->
            return ProgressiveMediaSource.Factory(dataSourceFactory).setLoadErrorHandlingPolicy(errorPolicy)
                .createMediaSource(base.setUri(s.url).build())
        }
        d.hlsUrl?.let { return hls().createMediaSource(base.setUri(it).build()) }
        d.dashUrl?.let { return dash().createMediaSource(base.setUri(it).build()) }
        throw IllegalStateException("No playable streams were found for this video")
    }

    const val UNSET = C.TIME_UNSET
}
