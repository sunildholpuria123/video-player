package com.powerplayer.app.player.video

import android.content.Context
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.SurfaceView
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.SubtitleView
import com.powerplayer.app.data.MediaItem
import java.io.File
import java.util.Locale
import kotlin.math.log10
import androidx.media3.common.MediaItem as ExoItem

/**
 * ExoPlayer (Media3) playback: first choice for common formats (MP4, MKV, WebM, MOV, TS, HLS,
 * DASH). It reports [VideoEngine.Listener.onError] with tryOtherEngine = true when it can't
 * decode the file or its sound/picture, so the screen can switch to VLC at the same position.
 */
@OptIn(UnstableApi::class)
class ExoVideoEngine(private val context: Context) : VideoEngine {

    override val kind = VideoEngine.Kind.EXO
    override var listener: VideoEngine.Listener? = null

    private val handler = Handler(Looper.getMainLooper())
    private val player: ExoPlayer = ExoPlayer.Builder(
        context,
        DefaultRenderersFactory(context).setEnableDecoderFallback(true),
    ).build()

    private var frame: AspectRatioFrameLayout? = null
    private var surface: SurfaceView? = null
    private var subtitles: SubtitleView? = null
    private var container: FrameLayout? = null
    private var current: MediaItem? = null
    private var options: VideoEngine.OpenOptions? = null
    private var extraSubtitles = mutableListOf<ExoItem.SubtitleConfiguration>()
    private var aspectIndex = 0
    private var videoRatio = 0f
    private var checkedTracks = false
    private var volumePercent = 100
    private var enhancer: LoudnessEnhancer? = null

    override val aspectModes = listOf("Fit", "Crop", "Stretch", "16:9", "4:3")

    private val ticker = object : Runnable {
        override fun run() {
            listener?.onTime(player.currentPosition)
            handler.postDelayed(this, 500)
        }
    }

    init {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                listener?.onPlayingChanged(isPlaying)
                handler.removeCallbacks(ticker)
                if (isPlaying) handler.post(ticker)
            }

            override fun onPlaybackStateChanged(state: Int) {
                listener?.onBuffering(state == Player.STATE_BUFFERING)
                if (state == Player.STATE_READY && player.duration != C.TIME_UNSET) listener?.onLength(player.duration)
                if (state == Player.STATE_ENDED) listener?.onEnded()
            }

            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.width <= 0 || size.height <= 0) return
                val w = (size.width * size.pixelWidthHeightRatio).toInt()
                videoRatio = w.toFloat() / size.height
                applyAspect()
                listener?.onVideoInfo(w, size.height, codecName(player.videoFormat?.sampleMimeType))
            }

            override fun onTracksChanged(tracks: Tracks) {
                listener?.onTracksChanged()
                if (!checkedTracks && !tracks.isEmpty) {
                    checkedTracks = true
                    checkDecodable(tracks)
                }
            }

            override fun onCues(cueGroup: CueGroup) {
                subtitles?.setCues(cueGroup.cues)
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                enhancer?.release(); enhancer = null
                applyVolume()
            }

            override fun onPlayerError(error: PlaybackException) {
                val network = error.errorCode in PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED..PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
                listener?.onError(error.errorCodeName.removePrefix("ERROR_CODE_").lowercase().replace('_', ' '), tryOtherEngine = !network)
            }
        })
    }

    /**
     * ExoPlayer quietly skips tracks it can't decode (e.g. DTS/AC3 audio on most phones). Treat a
     * file whose sound or picture would be missing as unsupported so VLC takes over.
     */
    private fun checkDecodable(tracks: Tracks) {
        fun hasType(type: Int) = tracks.groups.any { it.type == type }
        fun canPlay(type: Int) = tracks.groups.any { it.type == type && it.isSupported }
        val missing = when {
            hasType(C.TRACK_TYPE_VIDEO) && !canPlay(C.TRACK_TYPE_VIDEO) -> "video codec not supported"
            hasType(C.TRACK_TYPE_AUDIO) && !canPlay(C.TRACK_TYPE_AUDIO) -> "audio codec not supported"
            else -> null
        }
        if (missing != null) handler.post { listener?.onError(missing, tryOtherEngine = true) }
    }

    // ------------------------------------------------------------------ views

    override fun attach(container: FrameLayout) {
        this.container = container
        val f = frame ?: AspectRatioFrameLayout(context).also { frame = it }
        val sv = surface ?: SurfaceView(context).also { surface = it; f.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        val sub = subtitles ?: SubtitleView(context).also { subtitles = it }
        if (f.parent == null) container.addView(f, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        if (sub.parent == null) container.addView(sub, FrameLayout.LayoutParams(-1, -1))
        player.setVideoSurfaceView(sv)
        applySubtitleStyle()
        applyAspect()
    }

    override fun detach() {
        surface?.let { player.clearVideoSurfaceView(it) }
        frame?.let { (it.parent as? FrameLayout)?.removeView(it) }
        subtitles?.let { (it.parent as? FrameLayout)?.removeView(it) }
    }

    override val isAttached get() = frame?.parent != null

    override fun onSurfaceSizeChanged() = Unit // SurfaceView resizes and ExoPlayer adapts by itself.

    // ------------------------------------------------------------------ playback

    override fun open(item: MediaItem, startMs: Long, options: VideoEngine.OpenOptions) {
        current = item
        this.options = options
        extraSubtitles.clear()
        checkedTracks = false
        videoRatio = 0f
        prepare(item, startMs)
    }

    private fun prepare(item: MediaItem, startMs: Long) {
        val opts = options ?: return
        val params = player.trackSelectionParameters.buildUpon()
            .setPreferredTextLanguages(*opts.subtitleLanguages.toTypedArray())
            .setSelectUndeterminedTextLanguage(opts.subtitlesOn)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !opts.subtitlesOn)
            .build()
        player.trackSelectionParameters = params
        val mediaItem = ExoItem.Builder().setUri(item.uri).setSubtitleConfigurations(extraSubtitles.toList()).build()
        player.setMediaItem(mediaItem, startMs.coerceAtLeast(0))
        player.prepare()
        applySubtitleStyle()
    }

    override fun play() { player.play() }
    override fun pause() { player.pause() }
    override val isPlaying get() = player.isPlaying
    override val isEnded get() = player.playbackState == Player.STATE_ENDED
    override var time: Long
        get() = player.currentPosition
        set(v) { player.seekTo(v.coerceAtLeast(0)) }
    override val length get() = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
    override val isSeekable get() = player.isCurrentMediaItemSeekable
    override var rate: Float
        get() = player.playbackParameters.speed
        set(v) { player.setPlaybackSpeed(v) }

    override var volume: Int
        get() = volumePercent
        set(v) { volumePercent = v.coerceIn(0, 200); applyVolume() }

    /** 0–100 % uses the player volume; above that a LoudnessEnhancer adds up to ~+6 dB. */
    private fun applyVolume() {
        player.volume = (volumePercent.coerceAtMost(100) / 100f)
        if (volumePercent > 100) {
            val e = enhancer ?: runCatching { LoudnessEnhancer(player.audioSessionId) }.getOrNull()?.also { enhancer = it }
            e?.setTargetGain((2000 * log10(volumePercent / 100.0)).toInt())
            e?.enabled = true
        } else enhancer?.enabled = false
    }

    override val decoderLabel = "Hardware"

    // ------------------------------------------------------------------ tracks

    private fun tracksOf(type: Int): List<Pair<Tracks.Group, Int>> =
        player.currentTracks.groups.filter { it.type == type && it.isSupported }
            .flatMap { g -> (0 until g.length).filter { g.isTrackSupported(it) }.map { g to it } }

    private fun label(format: Format, fallback: String): String {
        val lang = format.language?.takeIf { it != "und" }?.let { Locale.forLanguageTag(it).displayLanguage }
        // Subtitles parsed during extraction report Media3's internal MIME; show the source codec.
        val codec = (if (format.sampleMimeType == MimeTypes.APPLICATION_MEDIA3_CUES) format.codecs else format.sampleMimeType)
            ?.substringAfter('/')?.removePrefix("x-")?.uppercase()?.take(8)
        val extra = listOfNotNull(
            format.label,
            codec,
            format.channelCount.takeIf { it > 0 }?.let { "${it}ch" },
        ).joinToString(" · ")
        return listOfNotNull(lang ?: fallback, extra.ifBlank { null }).joinToString("  ")
    }

    override fun audioTracks(): List<VideoEngine.Track> = tracksOf(C.TRACK_TYPE_AUDIO).mapIndexed { i, (g, t) ->
        VideoEngine.Track("${player.currentTracks.groups.indexOf(g)}:$t", label(g.getTrackFormat(t), "Track ${i + 1}"), g.isTrackSelected(t))
    }

    override fun selectAudioTrack(id: String) = selectTrack(id, C.TRACK_TYPE_AUDIO)

    override fun subtitleTracks(): List<VideoEngine.Track> {
        val disabled = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        val list = tracksOf(C.TRACK_TYPE_TEXT).mapIndexed { i, (g, t) ->
            VideoEngine.Track("${player.currentTracks.groups.indexOf(g)}:$t", label(g.getTrackFormat(t), "Subtitle ${i + 1}"), !disabled && g.isTrackSelected(t))
        }
        return listOf(VideoEngine.Track("off", "Off", disabled || list.none { it.selected })) + list
    }

    override fun selectSubtitleTrack(id: String) {
        if (id == "off") {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            subtitles?.setCues(emptyList())
        } else selectTrack(id, C.TRACK_TYPE_TEXT)
    }

    private fun selectTrack(id: String, type: Int) {
        val (gi, ti) = id.split(':').mapNotNull { it.toIntOrNull() }.takeIf { it.size == 2 }?.let { it[0] to it[1] } ?: return
        val group = player.currentTracks.groups.getOrNull(gi) ?: return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(type, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, ti))
            .build()
    }

    override fun addSubtitle(file: File, uri: Uri): Boolean {
        val item = current ?: return false
        val mime = when (file.extension.lowercase()) {
            "srt" -> MimeTypes.APPLICATION_SUBRIP
            "vtt" -> MimeTypes.TEXT_VTT
            "ass", "ssa" -> MimeTypes.TEXT_SSA
            "ttml", "dfxp", "xml" -> MimeTypes.APPLICATION_TTML
            else -> return false // other formats: VLC handles them
        }
        extraSubtitles += ExoItem.SubtitleConfiguration.Builder(Uri.fromFile(file))
            .setMimeType(mime).setLanguage("und").setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
        val pos = player.currentPosition
        val wasPlaying = player.isPlaying
        options = options?.copy(subtitlesOn = true)
        prepare(item, pos)
        if (wasPlaying) player.play()
        return true
    }

    override val supportsDelays = false
    override var audioDelayMs: Long = 0
    override var subtitleDelayMs: Long = 0

    override fun setAspectMode(index: Int) {
        aspectIndex = index.coerceIn(aspectModes.indices)
        applyAspect()
    }

    private fun applyAspect() {
        val f = frame ?: return
        when (aspectIndex) {
            1 -> { f.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM; f.setAspectRatio(videoRatio) }
            2 -> { f.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL; f.setAspectRatio(videoRatio) }
            3 -> { f.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT; f.setAspectRatio(16f / 9f) }
            4 -> { f.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT; f.setAspectRatio(4f / 3f) }
            else -> { f.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT; f.setAspectRatio(videoRatio) }
        }
    }

    private fun applySubtitleStyle() {
        val scale = (options?.subtitleScale ?: 100) / 100f
        subtitles?.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * scale)
        subtitles?.setApplyEmbeddedStyles(true)
    }

    override fun setEqualizer(preset: Int) = Unit // VLC-only feature

    override fun mediaInfo(): String {
        val sb = StringBuilder()
        player.currentTracks.groups.forEach { g ->
            for (i in 0 until g.length) {
                if (!g.isTrackSelected(i)) continue
                val f = g.getTrackFormat(i)
                when (g.type) {
                    C.TRACK_TYPE_VIDEO -> sb.append("Video  ${codecName(f.sampleMimeType)}  ${f.width}×${f.height}")
                        .append(if (f.frameRate > 0) String.format(Locale.US, "  %.2f fps", f.frameRate) else "").append('\n')
                    C.TRACK_TYPE_AUDIO -> sb.append("Audio  ${f.sampleMimeType?.substringAfter('/')?.uppercase()}  ${f.sampleRate} Hz  ${f.channelCount} ch")
                        .append(f.language?.let { "  [$it]" } ?: "").append('\n')
                    C.TRACK_TYPE_TEXT -> sb.append("Subtitle  ${f.sampleMimeType?.substringAfter('/')?.uppercase()}")
                        .append(f.language?.let { "  [$it]" } ?: "").append('\n')
                }
            }
        }
        return sb.toString()
    }

    override fun release() {
        handler.removeCallbacksAndMessages(null)
        detach()
        enhancer?.release()
        player.release()
    }

    companion object {
        fun codecName(mime: String?): String = when (mime) {
            null -> ""
            MimeTypes.VIDEO_H264 -> "H.264"
            MimeTypes.VIDEO_H265 -> "HEVC"
            MimeTypes.VIDEO_AV1 -> "AV1"
            MimeTypes.VIDEO_VP9 -> "VP9"
            MimeTypes.VIDEO_VP8 -> "VP8"
            MimeTypes.VIDEO_MP4V -> "MPEG-4"
            MimeTypes.VIDEO_MPEG2 -> "MPEG-2"
            MimeTypes.VIDEO_DOLBY_VISION -> "Dolby Vision"
            else -> mime.substringAfter('/').uppercase().take(8)
        }
    }
}
