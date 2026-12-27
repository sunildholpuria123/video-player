package com.powerplayer.app.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.AudioManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media.AudioAttributesCompat
import androidx.media.AudioFocusRequestCompat
import androidx.media.AudioManagerCompat
import androidx.media.VolumeProviderCompat
import androidx.media.session.MediaButtonReceiver
import com.powerplayer.app.R
import com.powerplayer.app.data.LastMusic
import com.powerplayer.app.data.LastMusicStore
import com.powerplayer.app.data.MediaItem
import com.powerplayer.app.data.PlayerPrefs
import com.powerplayer.app.ui.AudioPlayerActivity
import com.powerplayer.app.util.ArtLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.libvlc.MediaPlayer

data class AudioState(
    val item: MediaItem? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0,
    val lengthMs: Long = 0,
    val shuffle: Boolean = false,
    val repeatMode: Int = 0,
    val speed: Float = 1f,
    val sleepAtMs: Long = 0,
    val error: String? = null,
    /** e.g. "FLAC · 96 kHz · Stereo", filled once libVLC has parsed the track. */
    val quality: String = "",
    val eqPreset: Int = -1,
    val queueSize: Int = 0,
)

/**
 * Background music playback: libVLC player + MediaSession (lock screen, headset buttons,
 * Bluetooth, Android Auto/Wear controls) + media notification.
 */
class AudioPlaybackService : Service() {

    inner class LocalBinder : Binder() {
        val service: AudioPlaybackService get() = this@AudioPlaybackService
    }

    private val binder = LocalBinder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var prefs: PlayerPrefs
    private lateinit var player: MediaPlayer
    private lateinit var session: MediaSessionCompat
    private lateinit var audioManager: AudioManager
    private var focusRequest: AudioFocusRequestCompat? = null
    private var opened: OpenedMedia? = null
    private var artBitmap: Bitmap? = null
    private var sleepJob: Job? = null
    private var isForeground = false

    private var queue: List<MediaItem> = emptyList()
    private var order: MutableList<Int> = mutableListOf()  // play order (indices into queue)
    private var orderPos = 0

    private val _state = MutableStateFlow(AudioState())
    val state: StateFlow<AudioState> = _state

    val queueItems: List<MediaItem> get() = queue

    // Continue where the user left off: last queue, song and position (see LastMusicStore).
    private lateinit var lastMusic: LastMusicStore
    private var restoreJob: Job? = null
    /** Position to start from when a restored or stopped song is played again. */
    private var continueAtMs = 0L
    private var lastPlaceSave = 0L
    /** startService() was called, so the music outlives the screens bound to this service. */
    private var started = false
    /** After [stopPlayback]: late player events must not bring the notification back. */
    private var stopped = false

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) pause()
        }
    }
    private var noisyRegistered = false

    /**
     * Calls, alarms and navigation prompts take audio focus for a while (TRANSIENT): we pause and
     * resume afterwards, staying a foreground service the whole time so Android doesn't kill us
     * during a long call. Notification sounds only ask us to duck. Another player starting (LOSS)
     * is treated like the user pressing pause.
     */
    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                resumeOnFocusGain = false
                pause()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (player.isPlaying) {
                resumeOnFocusGain = true
                transientPause = true
                player.pause()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> player.volume = 30
            AudioManager.AUDIOFOCUS_GAIN -> {
                player.volume = 100
                if (resumeOnFocusGain) {
                    resumeOnFocusGain = false
                    player.play()
                }
                transientPause = false
            }
        }
    }
    private var resumeOnFocusGain = false
    /** True while paused by a call/alarm, so we keep the foreground notification. */
    private var transientPause = false

    /**
     * True only after a real pause (user, notification, headset, end of queue). libVLC also
     * reports Paused/Stopped while switching songs; those must NOT drop the foreground service,
     * because Android 12+ won't let a background app get it back for the next song.
     */
    private var userPauseRequested = false

    // CPU + Wi-Fi stay awake while playing with the screen off (libVLC decodes in our process).
    private val wakeLock by lazy {
        (getSystemService(POWER_SERVICE) as android.os.PowerManager)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "PowerPlayer:music")
            .apply { setReferenceCounted(false) }
    }
    @Suppress("DEPRECATION")
    private val wifiLock by lazy {
        (applicationContext.getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager)
            .createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "PowerPlayer:music")
            .apply { setReferenceCounted(false) }
    }

    private fun holdLocks(hold: Boolean) {
        if (hold) {
            if (!wakeLock.isHeld) wakeLock.acquire(6 * 60 * 60 * 1000L) // safety cap: 6 h
            val scheme = _state.value.item?.uri?.scheme
            if (scheme != "content" && scheme != "file" && !wifiLock.isHeld) wifiLock.acquire()
        } else {
            if (wakeLock.isHeld) wakeLock.release()
            if (wifiLock.isHeld) wifiLock.release()
        }
    }

    override fun onCreate() {
        super.onCreate()
        running = true
        prefs = PlayerPrefs(this)
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        player = MediaPlayer(VlcEngine.get(this))
        player.setEventListener(::onPlayerEvent)
        _state.value = _state.value.copy(shuffle = prefs.shuffle, repeatMode = prefs.repeatMode, eqPreset = prefs.eqPreset)
        applyEqualizer(prefs.eqPreset)
        instance = this
        lastMusic = LastMusicStore(this)

        session = MediaSessionCompat(this, "PowerPlayerAudio").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() = play()
                override fun onPause() = pause()
                override fun onSkipToNext() = next()
                override fun onSkipToPrevious() = previous()
                override fun onStop() = stopPlayback()
                override fun onSeekTo(pos: Long) = seekTo(pos)
                override fun onFastForward() = seekTo(player.time + 10_000)
                override fun onRewind() = seekTo(player.time - 10_000)
            })
            setSessionActivity(contentIntent())
            isActive = true
        }
        createChannel()
        restoreJob = scope.launch {
            val last = withContext(Dispatchers.IO) { lastMusic.load() } ?: return@launch
            if (queue.isEmpty() && pendingQueue == null) restore(last)
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        started = true
        when (intent?.action) {
            ACTION_PLAY_QUEUE -> {
                // Started with startForegroundService(): must go foreground right away.
                ensureForeground()
                pendingQueue?.let { (items, index) ->
                    pendingQueue = null
                    setQueue(items, index)
                }
            }
            Intent.ACTION_MEDIA_BUTTON -> {
                ensureForeground()
                // A headset button can start the app from nothing: load the last queue first.
                scope.launch {
                    restoreJob?.join()
                    if (queue.isEmpty()) { stopPlayback(); return@launch }
                    MediaButtonReceiver.handleIntent(session, intent)
                    // Any button but "play" on a restored queue: nothing to keep running for.
                    delay(1_500)
                    if (!player.hasMedia()) stopPlayback()
                }
            }
            ACTION_TOGGLE -> togglePlay()
            ACTION_NEXT -> next()
            ACTION_PREV -> previous()
            ACTION_PAUSE -> {
                pause()
                if (!player.hasMedia()) { started = false; stopSelf() }
            }
            ACTION_STOP -> stopPlayback()
        }
        return START_NOT_STICKY
    }

    // ---------------------------------------------------------------- queue

    fun setQueue(items: List<MediaItem>, startIndex: Int) {
        if (items.isEmpty()) return
        queue = items
        _state.value = _state.value.copy(queueSize = items.size)
        rebuildOrder(startIndex.coerceIn(items.indices))
        lastMusic.saveQueue(queue, order.toList())
        playCurrent()
    }

    /** Shows the last song, paused where it was left. Nothing plays until the user asks. */
    private fun restore(last: LastMusic) {
        queue = last.queue
        order = last.order.toMutableList()
        orderPos = last.orderPos
        val item = queue.getOrNull(currentIndex()) ?: return
        val nearEnd = item.durationMs > 0 && last.positionMs > item.durationMs - 3_000
        continueAtMs = if (!prefs.resumeEnabled || nearEnd) 0 else last.positionMs
        _state.value = _state.value.copy(
            item = item, positionMs = continueAtMs, lengthMs = item.durationMs, queueSize = queue.size,
        )
        pushPlaybackState() // lets a headset's play button work; no notification yet
    }

    private fun savePlace() {
        if (_state.value.item == null || queue.isEmpty()) return
        lastPlaceSave = android.os.SystemClock.elapsedRealtime()
        lastMusic.savePlace(orderPos, _state.value.positionMs)
    }

    private fun rebuildOrder(current: Int) {
        order = queue.indices.toMutableList()
        if (_state.value.shuffle) {
            order.remove(current)
            order.shuffle()
            order.add(0, current)
            orderPos = 0
        } else {
            orderPos = current
        }
    }

    private fun currentIndex(): Int = order.getOrNull(orderPos) ?: -1

    private fun playCurrent(startAtMs: Long = 0) {
        val item = queue.getOrNull(currentIndex()) ?: return
        userPauseRequested = false
        stopped = false
        continueAtMs = 0
        // Playing from a screen that is only bound: start the service too, or the music would
        // stop when that screen closes.
        if (!started) runCatching { startService(Intent(this, AudioPlaybackService::class.java)) }
        saveCurrentPosition()
        opened?.close()
        val media = try {
            VlcEngine.open(this, item.uri, prefs.hardwareDecoding)
        } catch (e: Exception) {
            _state.value = _state.value.copy(item = item, error = e.message)
            return
        }
        opened = media
        // Songs start from the beginning unless we continue one; long tracks (audiobooks,
        // podcasts) always resume.
        val saved = if (item.durationMs > 20 * 60_000) prefs.position(item.uri.toString()) else 0
        val startAt = if (startAtMs > 0) startAtMs else saved
        if (startAt > 0) media.media.addOption(":start-time=${startAt / 1000.0}")
        player.media = media.media
        media.media.release()
        _state.value = _state.value.copy(item = item, positionMs = startAt, lengthMs = item.durationMs, error = null, quality = "")
        savePlace()
        ensureForeground()
        if (requestFocus()) player.play()
        else android.util.Log.w("PowerPlayer", "audio focus denied; not starting playback")
        player.rate = _state.value.speed
        loadArt(item)
        updateSession()
    }

    /** Inserts [item] right after the current track. */
    fun addNext(item: MediaItem) {
        if (queue.isEmpty()) { setQueue(listOf(item), 0); return }
        val newIndex = queue.size
        queue = queue + item
        order.add(orderPos + 1, newIndex)
        lastMusic.saveQueue(queue, order.toList())
        _state.value = _state.value.copy(queueSize = queue.size)
    }

    /** Takes deleted files out of the queue; skips ahead if the current track was deleted. */
    fun removeFromQueue(uris: Set<String>) {
        if (queue.none { it.uri.toString() in uris }) return
        val current = queue.getOrNull(currentIndex())
        val currentDeleted = current != null && current.uri.toString() in uris
        val kept = queue.filterNot { it.uri.toString() in uris }
        if (kept.isEmpty()) {
            stopPlayback()
            queue = emptyList(); order = mutableListOf(); orderPos = 0
            _state.value = _state.value.copy(item = null, queueSize = 0, positionMs = 0, lengthMs = 0)
            lastMusic.clear()
            return
        }
        val oldOrder = order.mapNotNull { queue.getOrNull(it) }
        queue = kept
        val keptOrder = oldOrder.filterNot { it.uri.toString() in uris }
        order = keptOrder.map { item -> queue.indexOf(item) }.toMutableList()
        val nextAfterCurrent = oldOrder.drop(orderPos).firstOrNull { it.uri.toString() !in uris }
        orderPos = (if (currentDeleted) nextAfterCurrent else current)
            ?.let { keptOrder.indexOf(it) }?.coerceAtLeast(0) ?: 0
        _state.value = _state.value.copy(queueSize = queue.size)
        lastMusic.saveQueue(queue, order.toList())
        if (currentDeleted && (stopped || !player.hasMedia())) {
            // Not playing (restored or stopped queue): show the next song, but don't start it.
            val item = queue.getOrNull(currentIndex())
            continueAtMs = 0
            _state.value = _state.value.copy(item = item, positionMs = 0, lengthMs = item?.durationMs ?: 0)
        } else if (currentDeleted) { player.stop(); opened?.close(); playCurrent() }
        savePlace()
    }

    /** Remaining tracks in play order, starting with the current one. */
    fun upNext(): List<MediaItem> = order.drop(orderPos).mapNotNull { queue.getOrNull(it) }

    fun playUpcoming(offset: Int) {
        if (orderPos + offset in order.indices) { orderPos += offset; playCurrent() }
    }

    // ---------------------------------------------------------------- equalizer

    val equalizerPresets: List<String> by lazy { VlcEngine.equalizerPresets(this) }

    fun setEqualizerPreset(index: Int) {
        prefs.eqPreset = index
        applyEqualizer(index)
        _state.value = _state.value.copy(eqPreset = index)
    }

    private fun applyEqualizer(index: Int) {
        player.setEqualizer(VlcEngine.equalizer(index))
    }

    private fun readQuality() {
        val item = _state.value.item ?: return
        val media = player.media ?: return
        var quality = item.format
        for (i in 0 until media.trackCount) {
            val t = media.getTrack(i)
            if (t is org.videolan.libvlc.interfaces.IMedia.AudioTrack) {
                val khz = if (t.rate % 1000 == 0) "${t.rate / 1000}" else String.format(java.util.Locale.US, "%.1f", t.rate / 1000f)
                val ch = when (t.channels) { 1 -> "Mono"; 2 -> "Stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> "${t.channels} ch" }
                quality = listOf(item.format.ifEmpty { t.codec.uppercase() }, "$khz kHz", ch).joinToString(" · ")
                break
            }
        }
        media.release()
        _state.value = _state.value.copy(quality = quality)
    }

    fun playAt(index: Int) {
        val pos = order.indexOf(index)
        if (pos >= 0) { orderPos = pos; playCurrent() }
    }

    fun next(fromCompletion: Boolean = false) {
        if (queue.isEmpty()) return
        val st = _state.value
        if (fromCompletion && st.repeatMode == 2) { playCurrent(); return }
        if (orderPos + 1 < order.size) orderPos++
        else if (st.repeatMode == 1 || !fromCompletion) orderPos = 0
        else { pause(); seekTo(0); return }
        playCurrent()
    }

    /** Goes back to the start of the song first, unless [alwaysChangeSong]. */
    fun previous(alwaysChangeSong: Boolean = false) {
        if (queue.isEmpty()) return
        if (!alwaysChangeSong && player.time > 3_000) { seekTo(0); return }
        orderPos = if (orderPos > 0) orderPos - 1 else order.size - 1
        playCurrent()
    }

    // ---------------------------------------------------------------- transport

    fun play() {
        userPauseRequested = false
        // Android 17 only grants audio focus to visible apps or foreground services, so become a
        // foreground service first (allowed here: play comes from the user, a notification or a
        // media button).
        ensureForeground()
        if (stopped || !player.hasMedia()) { playCurrent(continueAtMs); return }
        if (player.playerState == org.videolan.libvlc.interfaces.IMedia.State.Ended) {
            playCurrent(); return
        }
        if (requestFocus()) player.play()
    }

    fun pause() {
        userPauseRequested = true
        transientPause = false
        resumeOnFocusGain = false
        if (player.isPlaying) player.pause()
    }

    fun togglePlay() = if (player.isPlaying) pause() else play()

    fun seekTo(ms: Long) {
        if (stopped || !player.hasMedia()) {
            // Restored or stopped song: remember the place, play() starts there.
            val length = _state.value.lengthMs
            continueAtMs = if (length > 0) ms.coerceIn(0, length) else ms.coerceAtLeast(0)
            _state.value = _state.value.copy(positionMs = continueAtMs)
            savePlace()
            return
        }
        val len = player.length
        player.time = if (len > 0) ms.coerceIn(0, len) else ms.coerceAtLeast(0)
        _state.value = _state.value.copy(positionMs = player.time)
        updateSession()
    }

    fun setSpeed(speed: Float) {
        player.rate = speed
        _state.value = _state.value.copy(speed = speed)
        updateSession()
    }

    fun toggleShuffle() {
        val s = !_state.value.shuffle
        prefs.shuffle = s
        _state.value = _state.value.copy(shuffle = s)
        if (queue.isNotEmpty()) {
            rebuildOrder(currentIndex().coerceAtLeast(0))
            lastMusic.saveQueue(queue, order.toList())
            savePlace()
        }
    }

    fun cycleRepeat() {
        val r = (_state.value.repeatMode + 1) % 3
        prefs.repeatMode = r
        _state.value = _state.value.copy(repeatMode = r)
    }

    /** Stops playback after [minutes]; 0 cancels the timer. */
    fun setSleepTimer(minutes: Int) {
        sleepJob?.cancel()
        if (minutes <= 0) {
            _state.value = _state.value.copy(sleepAtMs = 0); return
        }
        val at = System.currentTimeMillis() + minutes * 60_000L
        _state.value = _state.value.copy(sleepAtMs = at)
        sleepJob = scope.launch {
            delay(minutes * 60_000L)
            pause()
            _state.value = _state.value.copy(sleepAtMs = 0)
        }
    }

    fun stopPlayback() {
        saveCurrentPosition()
        savePlace()
        if (!stopped && player.hasMedia()) continueAtMs = _state.value.positionMs
        stopped = true
        started = false
        player.stop()
        abandonFocus()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        isForeground = false
        stopSelf()
    }

    private fun saveCurrentPosition() {
        val item = _state.value.item ?: return
        if (player.hasMedia()) prefs.savePosition(item.uri.toString(), player.time, player.length)
    }

    // ---------------------------------------------------------------- libVLC events

    private fun onPlayerEvent(event: MediaPlayer.Event) {
        when (event.type) {
            MediaPlayer.Event.Playing -> {
                registerNoisy(true)
                holdLocks(true)
                _state.value = _state.value.copy(isPlaying = true, error = null)
                if (_state.value.quality.isEmpty()) readQuality()
                updateSession()
            }
            MediaPlayer.Event.Paused, MediaPlayer.Event.Stopped -> {
                registerNoisy(false)
                holdLocks(false)
                _state.value = _state.value.copy(isPlaying = false)
                saveCurrentPosition()
                savePlace()
                updateSession(userPaused = userPauseRequested && !transientPause)
            }
            MediaPlayer.Event.TimeChanged -> {
                if (stopped) return
                _state.value = _state.value.copy(positionMs = event.timeChanged)
                // Also saved while playing, in case Android or the battery ends the app suddenly.
                if (android.os.SystemClock.elapsedRealtime() - lastPlaceSave > 5_000) savePlace()
                // Keep the reported position honest (it starts at 0 before libVLC knows the time).
                if (android.os.SystemClock.elapsedRealtime() - lastStatePush > 5_000) pushPlaybackState()
            }
            MediaPlayer.Event.LengthChanged -> {
                _state.value = _state.value.copy(lengthMs = event.lengthChanged)
                updateSession()
            }
            MediaPlayer.Event.EndReached -> {
                _state.value.item?.let { prefs.savePosition(it.uri.toString(), 0, 0) }
                next(fromCompletion = true)
            }
            MediaPlayer.Event.EncounteredError -> {
                _state.value = _state.value.copy(isPlaying = false, error = getString(R.string.playback_error))
                // Skip broken files instead of stalling the queue.
                if (queue.size > 1) scope.launch { delay(800); next(fromCompletion = true) }
            }
        }
    }

    // ---------------------------------------------------------------- audio focus / noisy

    private fun requestFocus(): Boolean {
        val req = focusRequest ?: AudioFocusRequestCompat.Builder(AudioManagerCompat.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributesCompat.Builder()
                    .setUsage(AudioAttributesCompat.USAGE_MEDIA)
                    .setContentType(AudioAttributesCompat.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setOnAudioFocusChangeListener(focusListener)
            .build().also { focusRequest = it }
        return AudioManagerCompat.requestAudioFocus(audioManager, req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonFocus() {
        focusRequest?.let { AudioManagerCompat.abandonAudioFocusRequest(audioManager, it) }
    }

    private fun registerNoisy(register: Boolean) {
        if (register && !noisyRegistered) {
            ContextCompat.registerReceiver(
                this, noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            noisyRegistered = true
        } else if (!register && noisyRegistered) {
            unregisterReceiver(noisyReceiver)
            noisyRegistered = false
        }
    }

    // ---------------------------------------------------------------- session + notification

    private fun loadArt(item: MediaItem) {
        artBitmap = null
        scope.launch {
            artBitmap = ArtLoader.load(this@AudioPlaybackService, item)
            updateSession()
        }
    }

    private fun updateSession(userPaused: Boolean = false) {
        val st = _state.value
        val item = st.item ?: return
        updateVolumeKeys()
        if (stopped || !player.hasMedia()) { pushPlaybackState(); return }
        session.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, item.title)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, item.subtitle)
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, st.lengthMs)
                .putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, artBitmap)
                .build()
        )
        pushPlaybackState()
        showNotification(st, item, userPaused)
    }

    // ---------------------------------------------------------------- hold volume keys = change song

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    private val volumeKeys = VolumeKeyHold(
        schedule = { delayMs, block ->
            val r = Runnable { block() }
            handler.postDelayed(r, delayMs);
            { handler.removeCallbacks(r) }
        },
        now = { android.os.SystemClock.elapsedRealtime() },
        onTap = ::changeVolume,
        onHold = { dir ->
            if (dir > 0) next() else previous(alwaysChangeSong = true)
            // The system already moved its own slider for this press; put it back.
            volumeProvider?.currentVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        },
    )
    private var volumeProvider: VolumeProviderCompat? = null

    private fun changeVolume(direction: Int) {
        // Outside the app the system shows its own slider for our session.
        val flags = if (volumeKeysFromScreen) AudioManager.FLAG_SHOW_UI else 0
        audioManager.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            if (direction > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, flags
        )
        volumeProvider?.currentVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
    }

    /**
     * Other apps / screen off: Android only sends volume keys to a media session that handles its
     * own volume, so while music plays the session does, and passes taps on to the music volume.
     * It gets +1/-1 when a key goes down and 0 when it is released.
     */
    private fun updateVolumeKeys() {
        val want = prefs.volumeKeysChangeSong && !stopped && !userPauseRequested && !transientPause &&
            player.hasMedia()
        if (want == (volumeProvider != null)) return
        if (!want) {
            volumeProvider = null
            volumeKeys.cancel()
            session.setPlaybackToLocal(AudioManager.STREAM_MUSIC)
            return
        }
        val provider = object : VolumeProviderCompat(
            VolumeProviderCompat.VOLUME_CONTROL_ABSOLUTE, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
            audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        ) {
            override fun onAdjustVolume(direction: Int) {
                volumeKeysFromScreen = false
                when {
                    direction == 0 -> {
                        if (!prefs.volumeReleaseSeen) prefs.volumeReleaseSeen = true
                        else volumeKeys.release()
                    }
                    // Until this phone has shown that it reports key releases, a hold can't be
                    // told from a tap, so just change the volume.
                    !prefs.volumeReleaseSeen -> changeVolume(direction)
                    else -> volumeKeys.press(direction)
                }
            }

            override fun onSetVolumeTo(volume: Int) {
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, volume, 0)
                currentVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            }
        }
        volumeProvider = provider
        session.setPlaybackToRemote(provider)
    }

    private var volumeKeysFromScreen = false

    /** Volume keys pressed while one of our music screens is open. True when handled. */
    private fun onScreenVolumeKey(event: KeyEvent): Boolean {
        val dir = if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP) 1 else -1
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount > 0) return volumeKeysFromScreen && volumeKeys.isPressed
                if (!prefs.volumeKeysChangeSong || !player.isPlaying) return false
                volumeKeysFromScreen = true
                volumeKeys.press(dir)
                return true
            }
            KeyEvent.ACTION_UP -> {
                if (!volumeKeysFromScreen || !volumeKeys.isPressed) return false
                volumeKeys.release()
                volumeKeysFromScreen = false
                return true
            }
        }
        return false
    }

    private var lastStatePush = 0L

    /** Position/state for the lock screen, Bluetooth and Android Auto (they extrapolate from it). */
    private fun pushPlaybackState() {
        val st = _state.value
        lastStatePush = android.os.SystemClock.elapsedRealtime()
        session.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(
                    PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
                        PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_SEEK_TO or
                        PlaybackStateCompat.ACTION_SKIP_TO_NEXT or PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackStateCompat.ACTION_STOP or PlaybackStateCompat.ACTION_FAST_FORWARD or
                        PlaybackStateCompat.ACTION_REWIND
                )
                .setState(
                    if (st.isPlaying) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED,
                    st.positionMs.coerceAtLeast(player.time).coerceAtLeast(0), if (st.isPlaying) st.speed else 0f
                )
                .build()
        )
    }

    private fun ensureForeground() {
        if (isForeground) return
        val st = _state.value
        val item = st.item ?: MediaItem(0, android.net.Uri.EMPTY, getString(R.string.app_name), isVideo = false)
        goForeground(buildNotification(st, item))
    }

    /**
     * Android 12+ can refuse to promote a service to the foreground while the app is in the
     * background. Never crash over it: fall back to a plain notification.
     */
    private fun goForeground(notification: Notification) {
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification,
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
            )
            isForeground = true
        } catch (e: Exception) {
            android.util.Log.w("PowerPlayer", "startForeground refused", e)
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
        }
    }

    private fun showNotification(st: AudioState, item: MediaItem, userPaused: Boolean) {
        val notification = buildNotification(st, item)
        if (st.isPlaying || (isForeground && !userPaused)) {
            goForeground(notification)
        } else {
            // Paused: let the user swipe the notification away.
            if (isForeground) {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
                isForeground = false
            }
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(st: AudioState, item: MediaItem): Notification {
        fun action(icon: Int, title: String, act: String) = NotificationCompat.Action(
            icon, title,
            PendingIntent.getService(
                this, act.hashCode(), Intent(this, AudioPlaybackService::class.java).setAction(act),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_nav_music)
            .setContentTitle(item.title)
            .setContentText(item.subtitle.ifEmpty { getString(R.string.unknown_artist) })
            .setLargeIcon(artBitmap)
            .setContentIntent(contentIntent())
            .setDeleteIntent(
                PendingIntent.getService(
                    this, 99, Intent(this, AudioPlaybackService::class.java).setAction(ACTION_STOP),
                    PendingIntent.FLAG_IMMUTABLE
                )
            )
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(st.isPlaying)
            .addAction(action(R.drawable.ic_prev, "Previous", ACTION_PREV))
            .addAction(
                if (st.isPlaying) action(R.drawable.ic_pause, "Pause", ACTION_TOGGLE)
                else action(R.drawable.ic_play, "Play", ACTION_TOGGLE)
            )
            .addAction(action(R.drawable.ic_next, "Next", ACTION_NEXT))
            .setStyle(
                androidx.media.app.NotificationCompat.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()
    }

    private fun contentIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, AudioPlayerActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW
            ).apply { setShowBadge(false) }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!player.isPlaying) stopPlayback()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        holdLocks(false)
        running = false
        instance = null
        saveCurrentPosition()
        savePlace()
        volumeKeys.cancel()
        registerNoisy(false)
        abandonFocus()
        sleepJob?.cancel()
        scope.cancel()
        player.setEventListener(null)
        player.stop()
        player.release()
        opened?.close()
        session.release()
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "playback"
        private const val NOTIFICATION_ID = 42
        const val ACTION_PLAY_QUEUE = "com.powerplayer.PLAY_QUEUE"
        const val ACTION_TOGGLE = "com.powerplayer.TOGGLE"
        const val ACTION_NEXT = "com.powerplayer.NEXT"
        const val ACTION_PREV = "com.powerplayer.PREV"
        const val ACTION_PAUSE = "com.powerplayer.PAUSE"
        const val ACTION_STOP = "com.powerplayer.STOP"

        // The queue can hold thousands of tracks: too big for an Intent, so pass it in memory.
        @Volatile
        var running = false
            private set

        @Volatile
        private var instance: AudioPlaybackService? = null

        fun onMediaDeleted(uris: Set<String>) {
            instance?.removeFromQueue(uris)
        }

        fun applyEqualizerIfRunning(preset: Int) {
            instance?.setEqualizerPreset(preset)
        }

        /** Settings › "Hold volume keys to change song" was switched. */
        fun refreshVolumeKeys() {
            instance?.updateVolumeKeys()
        }

        /** Music screens pass volume keys here first: hold = next/previous song. */
        fun handleVolumeKey(event: KeyEvent): Boolean {
            if (event.keyCode != KeyEvent.KEYCODE_VOLUME_UP && event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) return false
            return instance?.onScreenVolumeKey(event) ?: false
        }

        /** Adds to the running queue; false when nothing is playing. */
        fun playNext(item: MediaItem): Boolean {
            val s = instance ?: return false
            if (s.queue.isEmpty()) return false
            s.addNext(item); return true
        }

        @Volatile
        private var pendingQueue: Pair<List<MediaItem>, Int>? = null

        fun playQueue(context: Context, items: List<MediaItem>, index: Int) {
            pendingQueue = items to index
            ContextCompat.startForegroundService(
                context, Intent(context, AudioPlaybackService::class.java).setAction(ACTION_PLAY_QUEUE)
            )
        }

        /** Used when a video starts so two players don't fight over the speaker. */
        fun pauseIfRunning(context: Context) {
            if (!running) return
            runCatching {
                context.startService(Intent(context, AudioPlaybackService::class.java).setAction(ACTION_PAUSE))
            }
        }
    }
}
