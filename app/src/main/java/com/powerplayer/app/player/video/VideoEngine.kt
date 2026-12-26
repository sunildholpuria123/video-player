package com.powerplayer.app.player.video

import android.net.Uri
import android.widget.FrameLayout
import com.powerplayer.app.data.MediaItem
import java.io.File

/**
 * One video playback engine. The player screen talks only to this interface, so it works the
 * same with ExoPlayer (Media3) or libVLC. See [EnginePicker] for which one is used.
 */
interface VideoEngine {

    enum class Kind(val label: String) { EXO("EXO"), VLC("VLC") }

    data class Track(val id: String, val name: String, val selected: Boolean)

    data class OpenOptions(
        val hardwareDecoding: Boolean,
        /** Subtitle text scale in percent (75 / 100 / 140). */
        val subtitleScale: Int,
        /** Preferred subtitle languages, e.g. ["eng", "en"]. */
        val subtitleLanguages: List<String>,
        /** Turn subtitles on by default (preferred language, else the first track). */
        val subtitlesOn: Boolean,
        val equalizerPreset: Int,
    )

    interface Listener {
        fun onPlayingChanged(playing: Boolean)
        fun onBuffering(buffering: Boolean)
        fun onLength(ms: Long)
        fun onTime(ms: Long)
        /** Displayed size (pixel aspect applied) and a short codec name like "H.264". */
        fun onVideoInfo(width: Int, height: Int, codec: String)
        fun onTracksChanged()
        fun onEnded()
        /**
         * Playback failed. [tryOtherEngine] is true when the other engine is likely to manage
         * (unsupported codec/container, decoder error) so the screen can fall back to it.
         */
        fun onError(message: String, tryOtherEngine: Boolean)
    }

    val kind: Kind
    var listener: Listener?

    /** Puts the engine's video views inside [container] (and removes them in [detach]). */
    fun attach(container: FrameLayout)
    fun detach()
    val isAttached: Boolean

    fun open(item: MediaItem, startMs: Long, options: OpenOptions)
    fun play()
    fun pause()
    val isPlaying: Boolean
    val isEnded: Boolean
    var time: Long
    val length: Long
    val isSeekable: Boolean
    var rate: Float
    /** 0..200 %; above 100 is a software boost. */
    var volume: Int

    fun audioTracks(): List<Track>
    fun selectAudioTrack(id: String)
    /** Subtitle tracks, including an "Off" entry. */
    fun subtitleTracks(): List<Track>
    fun selectSubtitleTrack(id: String)
    fun addSubtitle(file: File, uri: Uri = Uri.fromFile(file)): Boolean

    /** Whether audio / subtitle delay can be adjusted with this engine. */
    val supportsDelays: Boolean
    var audioDelayMs: Long
    var subtitleDelayMs: Long

    /** Names of the picture modes this engine supports (first = Fit). */
    val aspectModes: List<String>
    fun setAspectMode(index: Int)

    fun setEqualizer(preset: Int)

    /** Called after a rotation / resize while playing. */
    fun onSurfaceSizeChanged()

    /** Short "Hardware"/"Software" description of the current decoder. */
    val decoderLabel: String

    fun mediaInfo(): String

    fun release()
}

/** Which engine plays what (Settings › Playback engine). */
object EnginePicker {

    /** Containers ExoPlayer can't open (or handles badly) go straight to VLC. */
    private val vlcFirstExtensions = setOf(
        "avi", "wmv", "asf", "flv", "f4v", "rm", "rmvb", "vob", "mpg", "mpeg", "mpe", "m1v", "m2v",
        "divx", "xvid", "ogm", "dat", "3g2", "mxf", "dv", "nsv", "ivf", "evo", "amv", "iso",
    )

    /** Stream types ExoPlayer has no built-in support for. */
    private val vlcFirstSchemes = setOf("rtmp", "rtmps", "rtsp", "rtp", "udp", "mms", "mmsh", "ftp", "smb", "sftp")

    /** @param mode 0 = Auto, 1 = VLC only, 2 = ExoPlayer only */
    fun pick(item: MediaItem, mode: Int): VideoEngine.Kind = when (mode) {
        1 -> VideoEngine.Kind.VLC
        2 -> VideoEngine.Kind.EXO
        else -> {
            val scheme = item.uri.scheme?.lowercase().orEmpty()
            val ext = (item.format.ifEmpty { item.title.substringAfterLast('.', "") }).lowercase()
            if (scheme in vlcFirstSchemes || ext in vlcFirstExtensions) VideoEngine.Kind.VLC
            else VideoEngine.Kind.EXO
        }
    }
}
