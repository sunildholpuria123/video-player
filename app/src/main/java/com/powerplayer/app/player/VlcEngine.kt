package com.powerplayer.app.player

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.interfaces.IMedia

/**
 * Process-wide libVLC instance. libVLC bundles FFmpeg/libavcodec plus its own demuxers, so it
 * plays practically every container (MKV, MP4, AVI, FLV, WMV/ASF, MOV, TS/M2TS, WebM, OGG, RM/RMVB,
 * 3GP, VOB, ISO...) and codec (H.264, HEVC, VP8/9, AV1, MPEG-2/4, DivX/Xvid, WMV, Theora,
 * AAC, MP3, AC3/E-AC3, DTS, TrueHD, FLAC, ALAC, APE, OPUS, Vorbis, WMA, AMR...) plus network
 * streams (HTTP, HLS, DASH, RTSP, RTMP, UDP, MMS).
 */
object VlcEngine {
    @Volatile
    private var instance: LibVLC? = null

    fun get(context: Context): LibVLC = instance ?: synchronized(this) {
        instance ?: LibVLC(
            context.applicationContext,
            arrayListOf(
                "--audio-time-stretch",          // keeps pitch when changing speed
                "--avcodec-threads=0",           // use every CPU core for software decoding
                // No forced chroma: hardware decoders render straight to the screen surface
                // (sharp, smooth, low battery). Forcing RV32 broke that on many phones.
                "--drop-late-frames",            // stay in sync instead of stuttering
                "--skip-frames",
                "--network-caching=1500",
                "--file-caching=600",
                "--subsdec-encoding=UTF-8",
                "--freetype-rel-fontsize=16",
                "--http-reconnect",
                "--quiet",
            )
        ).also { instance = it }
    }

    /** libVLC's built-in equalizer presets (Flat, Classical, Club, Dance, Full bass, Rock...). */
    fun equalizerPresets(context: Context): List<String> = get(context).let {
        // The native library must be loaded (by creating LibVLC) before Equalizer calls.
        (0 until org.videolan.libvlc.MediaPlayer.Equalizer.getPresetCount())
            .map { org.videolan.libvlc.MediaPlayer.Equalizer.getPresetName(it) }
    }

    fun equalizer(preset: Int): org.videolan.libvlc.MediaPlayer.Equalizer? =
        if (preset < 0) null else runCatching { org.videolan.libvlc.MediaPlayer.Equalizer.createFromPreset(preset) }.getOrNull()

    /**
     * Opens any URI type (content://, file://, http(s)://, rtsp://...) as a libVLC media.
     * The returned [OpenedMedia] must be closed once the player stops using it.
     */
    fun open(context: Context, uri: Uri, hardwareDecoding: Boolean): OpenedMedia {
        val lib = get(context)
        var pfd: ParcelFileDescriptor? = null
        val media: IMedia = if (uri.scheme == "content") {
            // libVLC can't resolve content:// itself, so give it a file descriptor.
            pfd = context.contentResolver.openFileDescriptor(uri, "r")
                ?: throw IllegalArgumentException("Cannot open $uri")
            Media(lib, pfd.fileDescriptor)
        } else {
            Media(lib, uri)
        }
        media.setHWDecoderEnabled(hardwareDecoding, false)
        return OpenedMedia(media, pfd)
    }
}

class OpenedMedia(val media: IMedia, private val pfd: ParcelFileDescriptor?) {
    fun close() {
        runCatching { pfd?.close() }
    }
}
