package com.powerplayer.app.data

import android.net.Uri
import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/** A single playable entry (local file or network stream). */
@Parcelize
data class MediaItem(
    val id: Long,
    val uri: Uri,
    val title: String,
    val subtitle: String = "",
    val durationMs: Long = 0,
    val sizeBytes: Long = 0,
    val folder: String = "",
    val dateAdded: Long = 0,
    val albumId: Long = -1,
    val isVideo: Boolean = true,
    /** Container shown as a badge: MKV, MP4, FLAC... */
    val format: String = "",
    val album: String = "",
    val width: Int = 0,
    val height: Int = 0,
) : Parcelable {
    val artist: String get() = subtitle
    val albumArtUri: Uri?
        get() = if (albumId >= 0) Uri.parse("content://media/external/audio/albumart/$albumId") else null
}
