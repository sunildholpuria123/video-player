package com.powerplayer.app.player.video

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.FrameLayout
import com.powerplayer.app.data.MediaItem
import com.powerplayer.app.player.OpenedMedia
import com.powerplayer.app.player.VlcEngine
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout
import java.io.File
import java.util.Locale

/** libVLC playback: plays practically every container and codec (the fallback engine). */
class VlcVideoEngine(private val context: Context) : VideoEngine {

    override val kind = VideoEngine.Kind.VLC
    override var listener: VideoEngine.Listener? = null

    private val player = MediaPlayer(VlcEngine.get(context))
    private val handler = Handler(Looper.getMainLooper())
    private var layout: VLCVideoLayout? = null
    private var container: FrameLayout? = null
    private var opened: OpenedMedia? = null
    private var current: MediaItem? = null
    private var options: VideoEngine.OpenOptions? = null
    private var hardware = true
    private var triedSoftware = false
    private var subtitlesChosen = false
    private var aspectIndex = 0
    private var lastSurfaceSize = 0L
    private var lastTrackCheck = 0L
    private var lastWidth = 0
    private var lastHeight = 0

    private val scaleTypes = listOf(
        MediaPlayer.ScaleType.SURFACE_BEST_FIT, MediaPlayer.ScaleType.SURFACE_FIT_SCREEN,
        MediaPlayer.ScaleType.SURFACE_FILL, MediaPlayer.ScaleType.SURFACE_16_9,
        MediaPlayer.ScaleType.SURFACE_4_3, MediaPlayer.ScaleType.SURFACE_ORIGINAL,
    )
    override val aspectModes = listOf("Fit", "Crop", "Stretch", "16:9", "4:3", "100%")

    init {
        player.setEventListener(::onEvent)
    }

    // ------------------------------------------------------------------ views

    override fun attach(container: FrameLayout) {
        this.container = container
        val l = layout ?: VLCVideoLayout(context).also { layout = it }
        if (l.parent == null) container.addView(l, FrameLayout.LayoutParams(-1, -1))
        if (!player.vlcVout.areViewsAttached()) player.attachViews(l, null, true, false)
        player.videoScale = scaleTypes[aspectIndex]
    }

    override fun detach() {
        if (player.vlcVout.areViewsAttached()) player.detachViews()
        layout?.let { (it.parent as? FrameLayout)?.removeView(it) }
    }

    override val isAttached get() = player.vlcVout.areViewsAttached()

    override fun onSurfaceSizeChanged() {
        val c = container ?: return
        val l = layout ?: return
        if (!player.vlcVout.areViewsAttached()) return
        val size = (c.width.toLong() shl 32) or c.height.toLong()
        if (size == lastSurfaceSize) return
        lastSurfaceSize = size
        player.detachViews()
        player.attachViews(l, null, true, false)
        player.videoScale = scaleTypes[aspectIndex]
        // A hardware decoder shows garbage on a new surface until the next keyframe; seeking
        // in place restarts it cleanly from the previous keyframe.
        handler.postDelayed({ if (player.isSeekable && player.hasMedia()) player.time = player.time }, 150)
    }

    // ------------------------------------------------------------------ playback

    override fun open(item: MediaItem, startMs: Long, options: VideoEngine.OpenOptions) {
        current = item
        this.options = options
        hardware = options.hardwareDecoding
        triedSoftware = !hardware
        // libVLC starts every file without delays.
        audioDelayMs = 0
        subtitleDelayMs = 0
        openInternal(item, startMs)
    }

    private fun openInternal(item: MediaItem, startMs: Long) {
        val opts = options ?: return
        player.stop()
        opened?.close()
        lastWidth = 0; lastHeight = 0
        val media = try {
            VlcEngine.open(context, item.uri, hardware)
        } catch (e: Exception) {
            listener?.onError(e.message ?: "Cannot open file", tryOtherEngine = false)
            return
        }
        opened = media
        media.media.addOption(":sub-text-scale=${opts.subtitleScale}")
        if (opts.subtitleLanguages.isNotEmpty()) media.media.addOption(":sub-language=${opts.subtitleLanguages.joinToString(",")}")
        if (startMs > 0) media.media.addOption(":start-time=${startMs / 1000.0}")
        subtitlesChosen = false
        player.media = media.media
        media.media.release()
        player.setEqualizer(VlcEngine.equalizer(opts.equalizerPreset))
    }

    override fun play() = player.play()
    override fun pause() = player.pause()
    override val isPlaying get() = player.isPlaying
    override val isEnded get() = player.playerState == IMedia.State.Ended
    override var time: Long
        get() = player.time
        set(v) { player.time = v }
    override val length get() = player.length
    override val isSeekable get() = player.isSeekable
    override var rate: Float
        get() = player.rate
        set(v) { player.rate = v }
    override var volume: Int
        get() = player.volume
        set(v) { player.volume = v.coerceIn(0, 200) }

    override val decoderLabel get() = if (hardware) "Hardware" else "Software"

    // ------------------------------------------------------------------ events

    private fun onEvent(e: MediaPlayer.Event) {
        val l = listener ?: return
        when (e.type) {
            MediaPlayer.Event.Buffering -> l.onBuffering(e.buffering < 100f)
            MediaPlayer.Event.Playing -> {
                // A delay chosen before playback began is ignored by libVLC, so set it again now.
                if (audioDelayMs != 0L) player.audioDelay = audioDelayMs * 1000
                if (subtitleDelayMs != 0L) player.spuDelay = subtitleDelayMs * 1000
                l.onBuffering(false); l.onPlayingChanged(true)
            }
            MediaPlayer.Event.Paused, MediaPlayer.Event.Stopped -> l.onPlayingChanged(false)
            MediaPlayer.Event.LengthChanged -> l.onLength(e.lengthChanged)
            MediaPlayer.Event.TimeChanged -> {
                l.onTime(e.timeChanged)
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastTrackCheck > 4_000) { lastTrackCheck = now; reportVideoInfo() }
            }
            MediaPlayer.Event.Vout -> if (e.voutCount > 0) reportVideoInfo(force = true)
            MediaPlayer.Event.ESAdded, MediaPlayer.Event.ESSelected -> {
                handler.postDelayed({ applyDefaultSubtitles() }, 300)
                l.onTracksChanged()
            }
            MediaPlayer.Event.EndReached -> handler.post { l.onEnded() }
            MediaPlayer.Event.EncounteredError -> handler.post {
                val item = current
                // Exotic streams can break hardware decoders: retry once in software.
                if (item != null && hardware && !triedSoftware) {
                    triedSoftware = true
                    hardware = false
                    openInternal(item, player.time.coerceAtLeast(0))
                    play()
                } else l.onError("This file can't be played", tryOtherEngine = true)
            }
        }
    }

    private fun reportVideoInfo(force: Boolean = false) {
        val t = player.currentVideoTrack ?: return
        var w = t.width
        var h = t.height
        if (t.orientation == IMedia.VideoTrack.Orientation.LeftBottom ||
            t.orientation == IMedia.VideoTrack.Orientation.RightTop
        ) { val x = w; w = h; h = x }
        if (t.sarDen > 0 && t.sarNum > 0) w = w * t.sarNum / t.sarDen
        if (w <= 0 || h <= 0) return
        if (!force && w == lastWidth && h == lastHeight) return
        lastWidth = w; lastHeight = h
        listener?.onVideoInfo(w, h, codecName(t.codec))
    }

    private fun applyDefaultSubtitles() {
        if (subtitlesChosen) return
        val opts = options ?: return
        val tracks = player.spuTracks ?: return
        val real = tracks.filter { it.id != -1 }
        if (real.isEmpty()) return
        subtitlesChosen = true
        if (!opts.subtitlesOn) { player.setSpuTrack(-1); return }
        if (player.spuTrack != -1) return
        val pick = real.firstOrNull { t -> val n = t.name.lowercase(); opts.subtitleLanguages.any { "[$it]" in n } }
            ?: real.first()
        player.setSpuTrack(pick.id)
        listener?.onTracksChanged()
    }

    // ------------------------------------------------------------------ tracks

    override fun audioTracks(): List<VideoEngine.Track> {
        val sel = player.audioTrack
        return (player.audioTracks ?: emptyArray()).map {
            VideoEngine.Track(it.id.toString(), if (it.id == -1) "Off" else it.name.ifBlank { "Track ${it.id}" }, it.id == sel)
        }
    }

    override fun selectAudioTrack(id: String) { id.toIntOrNull()?.let { player.setAudioTrack(it) } }

    override fun subtitleTracks(): List<VideoEngine.Track> {
        val sel = player.spuTrack
        val list = (player.spuTracks ?: emptyArray()).map {
            VideoEngine.Track(it.id.toString(), if (it.id == -1) "Off" else it.name.ifBlank { "Track ${it.id}" }, it.id == sel)
        }
        return list.ifEmpty { listOf(VideoEngine.Track("-1", "Off", true)) }
    }

    override fun selectSubtitleTrack(id: String) { id.toIntOrNull()?.let { player.setSpuTrack(it) } }

    override fun addSubtitle(file: File, uri: Uri): Boolean =
        player.addSlave(IMedia.Slave.Type.Subtitle, Uri.fromFile(file), true)

    override val supportsDelays = true
    override var audioDelayMs: Long = 0
        set(v) { field = v; player.audioDelay = v * 1000 }
    override var subtitleDelayMs: Long = 0
        set(v) { field = v; player.spuDelay = v * 1000 }

    override fun setAspectMode(index: Int) {
        aspectIndex = index.coerceIn(scaleTypes.indices)
        player.videoScale = scaleTypes[aspectIndex]
    }

    override fun setEqualizer(preset: Int) { player.setEqualizer(VlcEngine.equalizer(preset)) }

    override fun mediaInfo(): String {
        val sb = StringBuilder()
        val media = player.media ?: return ""
        for (i in 0 until media.trackCount) {
            when (val t = media.getTrack(i)) {
                is IMedia.VideoTrack -> sb.append("Video  ${codecName(t.codec)}  ${t.width}×${t.height}")
                    .append(if (t.frameRateDen > 0) String.format(Locale.US, "  %.2f fps", t.frameRateNum.toFloat() / t.frameRateDen) else "")
                    .append('\n')
                is IMedia.AudioTrack -> sb.append("Audio  ${t.codec.trim().uppercase()}  ${t.rate} Hz  ${t.channels} ch")
                    .append(t.language?.let { "  [$it]" } ?: "").append('\n')
                is IMedia.SubtitleTrack -> sb.append("Subtitle  ${t.codec.trim().uppercase()}")
                    .append(t.language?.let { "  [$it]" } ?: "").append('\n')
            }
        }
        media.release()
        return sb.toString()
    }

    override fun release() {
        handler.removeCallbacksAndMessages(null)
        player.setEventListener(null)
        detach()
        player.stop()
        player.release()
        opened?.close()
    }

    companion object {
        /** libVLC reports either a FourCC ("h264") or a description ("H264 - MPEG-4 AVC (part 10)"). */
        fun codecName(raw: String?): String {
            val c = raw?.trim()?.lowercase().orEmpty()
            return when {
                c.isEmpty() -> ""
                "hevc" in c || "h265" in c || c == "hvc1" || c == "hev1" -> "HEVC"
                "h264" in c || "avc" in c || c == "x264" -> "H.264"
                "av1" in c || c == "av01" -> "AV1"
                "vp9" in c || c == "vp90" || c == "vp09" -> "VP9"
                "vp8" in c || c == "vp80" -> "VP8"
                "mpeg-4" in c || c == "mp4v" || "xvid" in c || "divx" in c -> "MPEG-4"
                "mpeg-2" in c || "mpeg-1/2" in c || c == "mpgv" -> "MPEG-2"
                "wmv" in c || "vc-1" in c || c == "wvc1" -> "WMV"
                "theora" in c -> "Theora"
                "real" in c -> "RealVideo"
                else -> raw!!.substringBefore(" - ").trim().uppercase().take(8)
            }
        }
    }
}
