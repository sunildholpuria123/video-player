package com.powerplayer.app.data

import android.content.Context

/** Small persistent store: resume positions and player preferences. */
class PlayerPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("player_prefs", Context.MODE_PRIVATE)

    fun savePosition(key: String, positionMs: Long, lengthMs: Long) {
        // Forget the position when the user (almost) finished the media.
        val finished = lengthMs > 0 && positionMs > lengthMs - 5_000
        prefs.edit().apply {
            if (finished || positionMs < 3_000) { remove("pos_$key"); remove("ts_$key") }
            else { putLong("pos_$key", positionMs); putLong("ts_$key", System.currentTimeMillis()) }
        }.apply()
    }

    fun position(key: String): Long = prefs.getLong("pos_$key", 0L)

    fun lastPlayed(key: String): Long = prefs.getLong("ts_$key", 0L)

    /** Drops everything remembered about a file (used after it is deleted). */
    fun forget(key: String) {
        val favs = prefs.getStringSet("favorites", emptySet())!!.toMutableSet()
        favs.remove(key)
        prefs.edit().remove("pos_$key").remove("ts_$key").putStringSet("favorites", favs).apply()
    }

    var hardwareDecoding: Boolean
        get() = prefs.getBoolean("hw_decoding", true)
        set(v) = prefs.edit().putBoolean("hw_decoding", v).apply()

    var aspectIndex: Int
        get() = prefs.getInt("aspect", 0)
        set(v) = prefs.edit().putInt("aspect", v).apply()

    var shuffle: Boolean
        get() = prefs.getBoolean("shuffle", false)
        set(v) = prefs.edit().putBoolean("shuffle", v).apply()

    /** 0 = off, 1 = repeat all, 2 = repeat one */
    var repeatMode: Int
        get() = prefs.getInt("repeat", 0)
        set(v) = prefs.edit().putInt("repeat", v).apply()

    var videoSort: Int
        get() = prefs.getInt("video_sort", 0)
        set(v) = prefs.edit().putInt("video_sort", v).apply()

    var resumeEnabled: Boolean
        get() = prefs.getBoolean("resume", true)
        set(v) = prefs.edit().putBoolean("resume", v).apply()

    // ---- Settings screen (see design canvas › Settings)

    var playInBackground: Boolean
        get() = prefs.getBoolean("play_background", false)
        set(v) = prefs.edit().putBoolean("play_background", v).apply()

    /** Picture-in-picture on Home, unless the user chose audio-only background play. */
    val autoPip: Boolean get() = !playInBackground

    var subtitlesAuto: Boolean
        get() = prefs.getBoolean("subs_auto", true)
        set(v) = prefs.edit().putBoolean("subs_auto", v).apply()

    /** 0 small, 1 medium, 2 large */
    var subtitleSize: Int
        get() = prefs.getInt("subs_size", 1)
        set(v) = prefs.edit().putInt("subs_size", v).apply()

    var subtitleLanguage: Int
        get() = prefs.getInt("subs_lang", 0)
        set(v) = prefs.edit().putInt("subs_lang", v).apply()

    /** 0 off (100%), 1 = 150%, 2 = 200% */
    var boostLimit: Int
        get() = prefs.getInt("boost_limit", 2)
        set(v) = prefs.edit().putInt("boost_limit", v).apply()

    val maxVolumePercent: Int get() = when (boostLimit) { 0 -> 100; 1 -> 150; else -> 200 }

    var swipeBrightness: Boolean
        get() = prefs.getBoolean("swipe_brightness", true)
        set(v) = prefs.edit().putBoolean("swipe_brightness", v).apply()

    var swipeVolume: Boolean
        get() = prefs.getBoolean("swipe_volume", true)
        set(v) = prefs.edit().putBoolean("swipe_volume", v).apply()

    var swipeSeek: Boolean
        get() = prefs.getBoolean("swipe_seek", true)
        set(v) = prefs.edit().putBoolean("swipe_seek", v).apply()

    /** Music: hold volume up = next song, hold volume down = previous song. */
    var volumeKeysChangeSong: Boolean
        get() = prefs.getBoolean("volume_keys_song", true)
        set(v) = prefs.edit().putBoolean("volume_keys_song", v).apply()

    /** This phone tells media apps when a volume key is released (needed to detect a hold). */
    var volumeReleaseSeen: Boolean
        get() = prefs.getBoolean("volume_release_seen", false)
        set(v) = prefs.edit().putBoolean("volume_release_seen", v).apply()

    /** 0 = 5 s, 1 = 10 s, 2 = 30 s */
    var doubleTapSkip: Int
        get() = prefs.getInt("double_tap", 1)
        set(v) = prefs.edit().putInt("double_tap", v).apply()

    val skipMs: Long get() = when (doubleTapSkip) { 0 -> 5_000L; 2 -> 30_000L; else -> 10_000L }

    /** 0 = Auto (ExoPlayer, VLC fallback), 1 = VLC only, 2 = ExoPlayer only */
    var playbackEngine: Int
        get() = prefs.getInt("playback_engine", 0)
        set(v) = prefs.edit().putInt("playback_engine", v).apply()

    /** Animated background that follows the season, on the library screens. */
    var seasonBackground: Boolean
        get() = prefs.getBoolean("season_background", true)
        set(v) = prefs.edit().putBoolean("season_background", v).apply()

    var pureBlack: Boolean
        get() = prefs.getBoolean("pure_black", false)
        set(v) = prefs.edit().putBoolean("pure_black", v).apply()

    /** 0 orange, 1 blue, 2 green */
    var accent: Int
        get() = prefs.getInt("accent", 0)
        set(v) = prefs.edit().putInt("accent", v).apply()

    /** libVLC equalizer preset index, -1 = off */
    var eqPreset: Int
        get() = prefs.getInt("eq_preset", -1)
        set(v) = prefs.edit().putInt("eq_preset", v).apply()

    fun isFavorite(key: String) = prefs.getStringSet("favorites", emptySet())!!.contains(key)

    fun toggleFavorite(key: String): Boolean {
        val set = prefs.getStringSet("favorites", emptySet())!!.toMutableSet()
        val now = if (set.remove(key)) false else { set.add(key); true }
        prefs.edit().putStringSet("favorites", set).apply()
        return now
    }

    /** Most recent first, max 15. */
    var recentStreams: List<String>
        get() = prefs.getString("recent_streams", "")!!.split(SEP).filter { it.isNotBlank() }
        set(v) = prefs.edit().putString("recent_streams", v.take(15).joinToString(SEP)).apply()

    fun addRecentStream(url: String) {
        recentStreams = listOf(url) + recentStreams.filter { it != url }
    }

    fun clearHistory() {
        val keys = prefs.all.keys.filter { it.startsWith("pos_") || it.startsWith("ts_") }
        prefs.edit().apply { keys.forEach(::remove); remove("recent_streams") }.apply()
    }

    private companion object {
        const val SEP = "|||"
    }
}
