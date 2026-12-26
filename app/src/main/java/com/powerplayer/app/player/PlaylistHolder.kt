package com.powerplayer.app.player

import com.powerplayer.app.data.MediaItem

/** Hands a (possibly huge) playlist from the library screen to the video player without an Intent. */
object PlaylistHolder {
    @Volatile
    private var pending: Pair<List<MediaItem>, Int>? = null

    fun put(items: List<MediaItem>, index: Int) {
        pending = items to index
    }

    fun take(): Pair<List<MediaItem>, Int>? = pending.also { pending = null }
}
