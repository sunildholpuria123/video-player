package com.powerplayer.app.ui.library

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.powerplayer.app.data.MediaItem
import com.powerplayer.app.data.MediaRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Shared by the Videos and Music tabs so the media scan runs once. */
class LibraryViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = MediaRepository(app)

    private val _videos = MutableStateFlow<List<MediaItem>>(emptyList())
    val videos: StateFlow<List<MediaItem>> = _videos

    private val _audio = MutableStateFlow<List<MediaItem>>(emptyList())
    val audio: StateFlow<List<MediaItem>> = _audio

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading

    /** Bumped when the library should redraw (permission granted, returned from player). */
    val refreshTick = MutableStateFlow(0)

    /** Hides deleted files immediately, before the rescan finishes. */
    fun removeLocally(uris: Set<String>) {
        _videos.value = _videos.value.filterNot { it.uri.toString() in uris }
        _audio.value = _audio.value.filterNot { it.uri.toString() in uris }
    }

    fun load() {
        if (_loading.value) return
        _loading.value = true
        viewModelScope.launch {
            _videos.value = runCatching { repo.loadVideos() }.getOrDefault(emptyList())
            _audio.value = runCatching { repo.loadAudio() }.getOrDefault(emptyList())
            _loading.value = false
        }
    }
}
