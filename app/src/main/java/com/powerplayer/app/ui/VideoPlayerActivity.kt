package com.powerplayer.app.ui

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.media.AudioAttributesCompat
import androidx.media.AudioFocusRequestCompat
import androidx.media.AudioManagerCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.powerplayer.app.R
import com.powerplayer.app.data.MediaItem
import com.powerplayer.app.data.MediaRepository
import com.powerplayer.app.data.PlayerPrefs
import com.powerplayer.app.databinding.ActivityVideoPlayerBinding
import com.powerplayer.app.databinding.RowOptionBinding
import com.powerplayer.app.player.AudioPlaybackService
import com.powerplayer.app.player.BackgroundVideoService
import com.powerplayer.app.player.video.EnginePicker
import com.powerplayer.app.player.video.ExoVideoEngine
import com.powerplayer.app.player.video.VideoEngine
import com.powerplayer.app.player.video.VlcVideoEngine
import com.powerplayer.app.player.PlaylistHolder
import com.powerplayer.app.util.Format
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.abs

class VideoPlayerActivity : AppCompatActivity() {

    private lateinit var b: ActivityVideoPlayerBinding
    /** Active engine: ExoPlayer first, VLC as fallback (see [EnginePicker]). */
    private var engine: VideoEngine? = null
    private val isPlaying get() = engine?.isPlaying == true
    private var position: Long
        get() = engine?.time ?: 0L
        set(v) { engine?.time = v }
    private val length get() = engine?.length ?: 0L
    /** True once this video already switched engines, so we don't bounce back and forth. */
    private var fellBack = false
    private lateinit var prefs: PlayerPrefs
    private val tv by lazy { Tv.isTv(this) }
    private val remote get() = !b.root.isInTouchMode
    private lateinit var audioManager: AudioManager
    private val handler = Handler(Looper.getMainLooper())

    private var playlist: List<MediaItem> = emptyList()
    private var index = 0
    private var hwDecoding = true

    private var controlsVisible = true
    private var locked = false
    private var userSeeking = false
    private var speed = 1f
    private var audioDelayMs = 0L
    private var subtitleDelayMs = 0L
    private var repeatOne = false
    private var orientationLocked = false
    private var videoWidth = 0
    private var videoHeight = 0
    private var videoCodec = ""
    private var focusRequest: AudioFocusRequestCompat? = null

    private val aspectModes: List<String> get() = engine?.aspectModes ?: listOf("Fit")
    private var aspectIndex = 0
    private val speeds = floatArrayOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f, 4f)

    private enum class Tab(val label: String) { AUDIO("Audio"), SUBTITLES("Subtitles"), SPEED("Speed") }
    private var panelTab = Tab.SUBTITLES

    private val hideControls = Runnable { setControlsVisible(false) }
    private val hideToast = Runnable { b.toast.isVisible = false }
    private val hideLockPill = Runnable { b.lockPill.isVisible = false }
    private val hideTapLeft = Runnable { b.tapLeft.isVisible = false }
    private val hideTapRight = Runnable { b.tapRight.isVisible = false }
    private val hideMeters = Runnable {
        b.seekBox.isVisible = false
        b.brightnessBox.isVisible = false
        b.volumeBox.isVisible = false
    }
    private var tapCount = 0

    private val pickSubtitle = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(::loadExternalSubtitle)
    }

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        AppTheme.apply(this)
        super.onCreate(savedInstanceState)
        b = ActivityVideoPlayerBinding.inflate(layoutInflater)
        setContentView(b.root)
        FocusRing.attach(this)
        prefs = PlayerPrefs(this)
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        hwDecoding = prefs.hardwareDecoding
        aspectIndex = prefs.aspectIndex.coerceAtLeast(0)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemUi()

        b.volumeBar.max = 200f
        b.volumeBar.normalMax = 100f
        b.brightnessBar.max = 100f

        AudioPlaybackService.pauseIfRunning(this)
        setupControls()
        setupGestures()
        setupPanel()
        applySafeAreaPadding()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    b.panelRoot.isVisible -> closePanel()
                    locked -> showLockPill()
                    remote && controlsVisible -> setControlsVisible(false)
                    else -> finish()
                }
            }
        })
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        saveProgress()
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        val fromLibrary = PlaylistHolder.take()
        if (fromLibrary != null) {
            playlist = fromLibrary.first
            index = fromLibrary.second
        } else {
            val uri = intent.data ?: intent.getStringExtra(Intent.EXTRA_TEXT)?.let(Uri::parse)
            if (uri == null) { finish(); return }
            val item = MediaRepository.fromUri(this, uri, isVideo = true)
            index = 0
            if (uri.scheme == "content" || uri.scheme == "file") {
                // Opened from another app: read the picture size first so the screen can turn
                // before playback starts (rotating after start garbles hardware-decoded video).
                lifecycleScope.launch {
                    val (w, h) = withContext(Dispatchers.IO) { probeVideoSize(uri) }
                    playlist = listOf(item.copy(width = w, height = h))
                    loadCurrent()
                }
                return
            }
            playlist = listOf(item)
        }
        loadCurrent()
    }

    /** Displayed width/height of a local video (rotation metadata applied), or 0×0 if unknown. */
    private fun probeVideoSize(uri: Uri): Pair<Int, Int> = runCatching {
        val r = android.media.MediaMetadataRetriever()
        try {
            r.setDataSource(this, uri)
            val w = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) h to w else w to h
        } finally { r.release() }
    }.getOrDefault(0 to 0)

    override fun onStart() {
        super.onStart()
        engine?.let { if (!it.isAttached) it.attach(b.videoContainer) }
    }

    override fun onResume() {
        super.onResume()
        hideSystemUi()
        // Android can briefly "resume" us while the phone is asleep/locked (e.g. when a call
        // screen closes). Only leave background mode when the user can really see the player.
        if (inBackground && userCanSeePlayer()) {
            inBackground = false
            BackgroundVideoService.stop(this)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && inBackground && userCanSeePlayer()) {
            inBackground = false
            BackgroundVideoService.stop(this)
        }
    }

    private fun userCanSeePlayer(): Boolean {
        val power = getSystemService(POWER_SERVICE) as android.os.PowerManager
        val keyguard = getSystemService(KEYGUARD_SERVICE) as android.app.KeyguardManager
        return power.isInteractive && !keyguard.isKeyguardLocked
    }

    override fun onPause() {
        super.onPause()
        if (!isInPip()) {
            if (keepPlayingInBackground()) {
                // Still in front at this moment, so Android lets us start the foreground service.
                val wasRunning = inBackground && BackgroundVideoService.isRunning
                inBackground = true
                BackgroundVideoService.controller = backgroundController
                if (!wasRunning) BackgroundVideoService.update(this)
            } else engine?.pause()
            saveProgress()
        }
    }

    override fun onStop() {
        super.onStop()
        saveProgress()
        if (!inBackground && !isInPip()) engine?.pause()
        engine?.detach()
    }

    /** Settings › "Play in background": the sound keeps going when you leave the player. */
    private fun keepPlayingInBackground() =
        prefs.playInBackground && !isFinishing && (isPlaying || resumeOnFocusGain || inBackground)

    /** True while the sound plays on after leaving the player (BackgroundVideoService running). */
    private var inBackground = false

    private val backgroundController = object : BackgroundVideoService.Controller {
        override val isPlaying get() = this@VideoPlayerActivity.isPlaying
        override val title get() = playlist.getOrNull(index)?.title ?: getString(R.string.app_name)
        override fun togglePlay() {
            handler.post { this@VideoPlayerActivity.togglePlay() }
        }
        override fun stopFromNotification() {
            handler.post { engine?.pause(); saveProgress(); finish() }
        }
    }

    override fun onDestroy() {
        if (BackgroundVideoService.controller === backgroundController) BackgroundVideoService.stop(this)
        handler.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(pipReceiver) }
        abandonFocus()
        engine?.release()
        engine = null
        super.onDestroy()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Home while a video plays -> keep watching in a floating window (Android 12+ does this itself).
        if (prefs.autoPip && isPlaying && Build.VERSION.SDK_INT in 26..30) enterPip()
    }

    // ------------------------------------------------------------------ loading

    private fun loadCurrent() {
        val item = playlist.getOrNull(index) ?: return
        fellBack = false
        externalSubtitle = null
        openMedia(item, resume = prefs.resumeEnabled)
    }

    /** Creates (or reuses) the engine of the wanted kind and puts its views on screen. */
    private fun useEngine(kind: VideoEngine.Kind): VideoEngine {
        engine?.takeIf { it.kind == kind }?.let { return it }
        engine?.release()
        val e = if (kind == VideoEngine.Kind.EXO) ExoVideoEngine(this) else VlcVideoEngine(this)
        e.listener = engineListener
        engine = e
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) e.attach(b.videoContainer)
        aspectIndex = aspectIndex.coerceIn(e.aspectModes.indices)
        e.setAspectMode(aspectIndex)
        b.btnAspect.text = e.aspectModes[aspectIndex]
        return e
    }

    private fun openMedia(item: MediaItem, resume: Boolean, startAt: Long = -1, forceKind: VideoEngine.Kind? = null) {
        engine?.pause()
        b.title.text = item.title
        b.btnPrev.alpha = if (index > 0) 1f else 0.35f
        b.btnNext.alpha = if (index < playlist.lastIndex) 1f else 0.35f
        b.seekBar.progress = 0
        b.position.text = Format.time(0)
        b.duration.text = Format.time(item.durationMs)
        videoWidth = item.width; videoHeight = item.height; videoCodec = ""
        // Turn the screen BEFORE the video surface is created: rotating afterwards made hardware
        // decoders draw stretched, blurry or green frames.
        val rotating = applyOrientationFor(item.width, item.height)

        val e = useEngine(forceKind ?: EnginePicker.pick(item, prefs.playbackEngine))
        renderBadges()
        val languages = com.powerplayer.app.ui.library.SettingsFragment.SUB_LANGUAGES
            .getOrNull(prefs.subtitleLanguage)?.second?.split(',').orEmpty()
        val options = VideoEngine.OpenOptions(
            hardwareDecoding = hwDecoding,
            subtitleScale = when (prefs.subtitleSize) { 0 -> 75; 2 -> 140; else -> 100 },
            subtitleLanguages = languages,
            subtitlesOn = prefs.subtitlesAuto,
            equalizerPreset = prefs.eqPreset,
        )
        val resumeAt = if (startAt >= 0) startAt else if (resume) prefs.position(key(item)) else 0
        if (resumeAt > 0 && startAt < 0) showToast(getString(R.string.resume_from, Format.time(resumeAt)))
        e.open(item, resumeAt, options)
        audioDelayMs = 0; subtitleDelayMs = 0

        startPending = true
        handler.removeCallbacks(startPlayback)
        if (rotating) handler.postDelayed(startPlayback, 900) // safety net if no rotation arrives
        else startPlayback.run()
        updatePipParams()
        showControls()
    }

    /** Switches this video to the other engine at the current position. */
    private fun switchEngine(reason: String?) {
        val item = playlist.getOrNull(index) ?: return
        val other = if (engine?.kind == VideoEngine.Kind.EXO) VideoEngine.Kind.VLC else VideoEngine.Kind.EXO
        val pos = position.coerceAtLeast(0)
        openMedia(item, resume = false, startAt = pos, forceKind = other)
        showToast(if (reason != null) "Switched to ${if (other == VideoEngine.Kind.VLC) "VLC" else "ExoPlayer"}: $reason"
        else "Engine: ${if (other == VideoEngine.Kind.VLC) "VLC" else "ExoPlayer"}")
    }

    /** Last subtitle file the user loaded for this video, to carry over when the engine changes. */
    private var externalSubtitle: File? = null

    /**
     * Audio / subtitle delay. ExoPlayer can't shift them, so the first change moves the video to
     * VLC at the same position, keeping the chosen tracks, loaded subtitle and volume.
     */
    private fun changeDelay(audio: Boolean, deltaMs: Long) {
        if (audio) audioDelayMs = (audioDelayMs + deltaMs).coerceIn(-10_000, 10_000)
        else subtitleDelayMs = (subtitleDelayMs + deltaMs).coerceIn(-30_000, 30_000)
        val old = engine ?: return
        if (!old.supportsDelays) {
            val audioMs = audioDelayMs
            val subtitleMs = subtitleDelayMs
            val volume = old.volume
            val audioTracks = old.audioTracks()
            val subtitleTracks = old.subtitleTracks()
            val subtitle = externalSubtitle
            fellBack = true
            switchEngine("sync")
            audioDelayMs = audioMs; subtitleDelayMs = subtitleMs // openMedia() cleared them
            val vlc = engine
            handler.postDelayed({
                if (vlc == null || engine !== vlc) return@postDelayed
                if (volume != 100) vlc.volume = volume
                matching(audioTracks, vlc.audioTracks())?.let { vlc.selectAudioTrack(it) }
                if (subtitleTracks.firstOrNull { it.selected }?.name == "Off") {
                    vlc.subtitleTracks().firstOrNull { it.id == "-1" }?.let { vlc.selectSubtitleTrack(it.id) }
                } else if (subtitle != null) vlc.addSubtitle(subtitle)
                else matching(subtitleTracks, vlc.subtitleTracks())?.let { vlc.selectSubtitleTrack(it) }
                if (b.panelRoot.isVisible && b.panelTabs.isVisible) renderPanelTab()
            }, 1_200)
        }
        engine?.audioDelayMs = audioDelayMs
        engine?.subtitleDelayMs = subtitleDelayMs
        renderPanelTab()
    }

    /** The track in [new] at the same place as the selected one in [old], if the lists line up. */
    private fun matching(old: List<VideoEngine.Track>, new: List<VideoEngine.Track>): String? {
        val a = old.filter { it.id != "off" }
        val c = new.filter { it.id != "-1" }
        if (a.size != c.size) return null
        return c.getOrNull(a.indexOfFirst { it.selected })?.id
    }

    private val engineListener = object : VideoEngine.Listener {
        override fun onPlayingChanged(playing: Boolean) {
            if (playing) b.buffering.isVisible = false
            b.btnPlay.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
            b.btnPlay.contentDescription = if (playing) "Pause" else "Play"
            if (playing) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            updatePipParams()
            if (inBackground) BackgroundVideoService.refresh()
        }

        override fun onBuffering(buffering: Boolean) {
            b.buffering.isVisible = buffering
        }

        override fun onLength(ms: Long) {
            b.seekBar.max = ms.toInt()
            b.duration.text = Format.time(ms)
        }

        override fun onTime(ms: Long) {
            if (!userSeeking) {
                b.seekBar.progress = ms.toInt()
                b.position.text = Format.time(ms)
            }
        }

        override fun onVideoInfo(width: Int, height: Int, codec: String) {
            videoWidth = width; videoHeight = height; videoCodec = codec
            renderBadges()
            applyOrientationFor(width, height)
            updatePipParams()
        }

        override fun onTracksChanged() {
            if (b.panelRoot.isVisible && b.panelTabs.isVisible && panelTab != Tab.SPEED) renderPanelTab()
        }

        override fun onEnded() {
            playlist.getOrNull(index)?.let { prefs.savePosition(key(it), 0, 0) }
            handler.post { if (repeatOne) loadCurrent() else playNext(auto = true) }
        }

        override fun onError(message: String, tryOtherEngine: Boolean) {
            // Auto mode: ExoPlayer couldn't play it (or its sound/picture) -> VLC, same position.
            if (tryOtherEngine && !fellBack && prefs.playbackEngine == 0) {
                fellBack = true
                switchEngine(message)
                return
            }
            onPlaybackError(message)
        }
    }

    private fun key(item: MediaItem) = item.uri.toString()

    /** Requests the video's orientation; returns true if the screen still has to rotate. */
    private fun applyOrientationFor(w: Int, h: Int): Boolean {
        // Turning the screen on a TV would show the picture sideways.
        if (tv || orientationLocked || locked || w <= 0 || h <= 0) return false
        val portrait = h > w
        val wanted = if (portrait) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        if (requestedOrientation != wanted) requestedOrientation = wanted
        val current = resources.configuration.orientation
        return if (portrait) current != Configuration.ORIENTATION_PORTRAIT
        else current != Configuration.ORIENTATION_LANDSCAPE
    }

    /** Playback waits for a pending rotation so the surface is created at its final size. */
    private var startPending = false
    private val startPlayback = Runnable {
        if (!startPending) return@Runnable
        startPending = false
        if (requestFocus()) engine?.play()
        engine?.rate = speed
    }

    /** After a rotation, give libVLC a fresh surface of the new size (keeps the picture sharp). */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (isInPip()) return
        if (startPending) {
            // Rotation finished before playback began: start now, at the right size.
            handler.removeCallbacks(startPlayback)
            b.videoContainer.post(startPlayback)
            return
        }
        b.videoContainer.post { engine?.onSurfaceSizeChanged() }
    }

    private fun saveProgress() {
        val item = playlist.getOrNull(index) ?: return
        if (length > 0) prefs.savePosition(key(item), position, length)
    }

    private fun playNext(auto: Boolean = false) {
        if (index < playlist.lastIndex) {
            saveProgress(); index++; loadCurrent()
        } else if (auto) {
            finish()
        }
    }

    private fun playPrevious() {
        if (position > 5_000 || index == 0) { position = 0; return }
        saveProgress(); index--; loadCurrent()
    }

    private fun renderBadges() {
        val badges = mutableListOf<String>()
        val shortSide = minOf(videoWidth, videoHeight)
        val longSide = maxOf(videoWidth, videoHeight)
        when {
            longSide >= 3800 || shortSide >= 2100 -> badges += "4K"
            shortSide >= 1400 -> badges += "1440p"
            shortSide >= 1000 -> badges += "1080p"
            shortSide >= 700 -> badges += "720p"
            shortSide > 0 -> badges += "${shortSide}p"
        }
        if (videoCodec.isNotEmpty()) badges += videoCodec
        playlist.getOrNull(index)?.format?.takeIf { it.isNotEmpty() && it != videoCodec }?.let { badges += it }
        engine?.let { badges += it.kind.label; badges += if (it.decoderLabel == "Hardware") "HW" else "SW" }
        b.badges.removeAllViews()
        val dp = resources.displayMetrics.density
        badges.forEach { text ->
            b.badges.addView(TextView(this, null, 0, R.style.Text_Badge).apply {
                this.text = text
                setBackgroundResource(R.drawable.bg_badge_glass)
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (6 * dp).toInt() }
            })
        }
    }

    private fun onPlaybackError(message: String) {
        val item = playlist.getOrNull(index) ?: return
        b.buffering.isVisible = false
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.playback_error)
            .setMessage("${item.title}\n\n$message")
            .setPositiveButton(if (index < playlist.lastIndex) "Next" else "Close") { _, _ ->
                if (index < playlist.lastIndex) playNext() else finish()
            }
            .setNeutralButton("Try ${if (engine?.kind == VideoEngine.Kind.EXO) "VLC" else "ExoPlayer"}") { _, _ -> switchEngine(null) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ------------------------------------------------------------------ controls

    private fun setupControls() {
        b.btnBack.setOnClickListener { finish() }
        b.btnPlay.setOnClickListener { togglePlay(); showControls() }
        val skipSec = (prefs.skipMs / 1000).toString()
        b.rewindLabel.text = skipSec
        b.forwardLabel.text = skipSec
        b.btnRewind.contentDescription = "Back $skipSec seconds"
        b.btnForward.contentDescription = "Forward $skipSec seconds"
        b.btnRewind.setOnClickListener { seekBy(-prefs.skipMs); showControls() }
        b.btnForward.setOnClickListener { seekBy(prefs.skipMs); showControls() }
        b.btnNext.setOnClickListener { playNext() }
        b.btnPrev.setOnClickListener { playPrevious() }
        b.btnAudio.setOnClickListener { openPanel(Tab.AUDIO) }
        b.btnSubtitle.setOnClickListener { openPanel(Tab.SUBTITLES) }
        b.btnSpeed.setOnClickListener { openPanel(Tab.SPEED) }
        b.btnSync.setOnClickListener { openPanel(Tab.AUDIO) }
        b.btnMore.setOnClickListener { openMorePanel() }
        b.btnAspect.setOnClickListener { cycleAspect() }
        b.btnAspect.text = aspectModes.getOrElse(aspectIndex) { "Fit" }
        b.btnPip.isVisible = Build.VERSION.SDK_INT >= 26 &&
            packageManager.hasSystemFeature("android.software.picture_in_picture")
        b.btnPip.setOnClickListener { enterPip() }
        b.btnRotate.setOnClickListener {
            orientationLocked = true
            requestedOrientation =
                if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        b.btnLock.setOnClickListener { setLocked(true) }
        b.btnRotate.isVisible = !tv
        b.btnLock.isVisible = !tv
        b.lockPill.setOnClickListener { setLocked(false) }

        b.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) b.position.text = Format.time(progress.toLong())
            }
            override fun onStartTrackingTouch(sb: SeekBar) {
                userSeeking = true
                handler.removeCallbacks(hideControls)
            }
            override fun onStopTrackingTouch(sb: SeekBar) {
                userSeeking = false
                position = sb.progress.toLong()
                showControls()
            }
        })
    }

    private fun togglePlay() {
        resumeOnFocusGain = false
        val e = engine ?: return
        if (e.isPlaying) e.pause()
        else if (e.isEnded) loadCurrent()
        else if (requestFocus()) e.play()
    }

    private fun seekBy(deltaMs: Long) {
        val len = length
        val target = (position + deltaMs).let { if (len > 0) it.coerceIn(0, len) else it.coerceAtLeast(0) }
        position = target
        b.seekBar.progress = target.toInt()
        b.position.text = Format.time(target)
    }

    private fun setControlsVisible(visible: Boolean) {
        controlsVisible = visible
        b.controls.animate().cancel()
        b.controls.animate().alpha(if (visible) 1f else 0f).setDuration(180).withEndAction {
            b.controls.isVisible = controlsVisible
        }.start()
        if (visible) b.controls.isVisible = true
        if (!visible) hideSystemUi()
    }

    private fun showControls() {
        if (locked || isInPip() || b.panelRoot.isVisible) return
        val appearing = !controlsVisible || !b.controls.isVisible
        setControlsVisible(true)
        handler.removeCallbacks(hideControls)
        handler.postDelayed(hideControls, if (remote) 6_000 else 3_500)
        // Always start on Play: Android itself would pick the first button, which is Back.
        if (remote && (appearing || !b.controls.hasFocus())) b.btnPlay.requestFocus()
    }

    // ------------------------------------------------------------------ remote control / keyboard

    private val seekRepeat = KeyRepeat()
    /** Key whose press we handled: its release must not reach a button that appeared meanwhile. */
    private var handledKey = 0

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_UP && event.keyCode == handledKey) { handledKey = 0; return true }
        if (event.action == KeyEvent.ACTION_DOWN && onRemoteKey(event)) { handledKey = event.keyCode; return true }
        return super.dispatchKeyEvent(event)
    }

    private fun onRemoteKey(event: KeyEvent): Boolean {
        val key = event.keyCode
        val first = event.repeatCount == 0
        when (key) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> if (first) togglePlay()
            KeyEvent.KEYCODE_MEDIA_PLAY -> if (first && !isPlaying) togglePlay()
            KeyEvent.KEYCODE_MEDIA_PAUSE -> if (first && isPlaying) togglePlay()
            KeyEvent.KEYCODE_MEDIA_STOP -> if (first) finish()
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> if (seekRepeat.accept(event)) doubleTapSeek(forward = true)
            KeyEvent.KEYCODE_MEDIA_REWIND -> if (seekRepeat.accept(event)) doubleTapSeek(forward = false)
            KeyEvent.KEYCODE_MEDIA_NEXT -> if (first) playNext()
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> if (first) playPrevious()
            else -> return onArrowKey(event)
        }
        return true
    }

    private fun onArrowKey(event: KeyEvent): Boolean {
        val key = event.keyCode
        val back = key == KeyEvent.KEYCODE_DPAD_LEFT
        val sideways = back || key == KeyEvent.KEYCODE_DPAD_RIGHT
        val ok = Tv.isOk(key)
        if (!ok && !sideways && key != KeyEvent.KEYCODE_DPAD_UP && key != KeyEvent.KEYCODE_DPAD_DOWN &&
            key != KeyEvent.KEYCODE_MENU) return false
        if (b.panelRoot.isVisible) return false // normal movement between the options
        if (locked) {
            if (ok && b.lockPill.isVisible && event.repeatCount == 0) setLocked(false) else showLockPill()
            return true
        }
        if (key == KeyEvent.KEYCODE_MENU) { openMorePanel(); return true }
        if (controlsVisible) {
            if (sideways && b.seekBar.isFocused) {
                if (seekRepeat.accept(event)) seekBy(if (back) -prefs.skipMs else prefs.skipMs)
                showControls()
                return true
            }
            showControls() // keep them on screen while the user moves around
            return false
        }
        // Only the picture is showing: Left/Right skip, OK pauses, anything else brings the controls.
        when {
            sideways -> if (seekRepeat.accept(event)) doubleTapSeek(forward = !back)
            ok -> if (event.repeatCount == 0) { togglePlay(); showControls() }
            else -> showControls()
        }
        return true
    }

    /** After (re)building the side panel: select its current option, unless +/- is being pressed. */
    private fun focusPanel() {
        if (!remote || b.panelFooter.hasFocus()) return
        val rows = (0 until b.panelContent.childCount).map { b.panelContent.getChildAt(it) }
        val target = rows.firstOrNull { it.tag == SELECTED_ROW } ?: rows.firstOrNull()
        target?.post { target.requestFocus() }
    }

    private fun setLocked(lock: Boolean) {
        locked = lock
        if (lock) {
            setControlsVisible(false)
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
            showLockPill()
        } else {
            b.lockPill.isVisible = false
            if (!orientationLocked) {
                requestedOrientation = if (videoHeight > videoWidth) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
            showControls()
        }
    }

    private fun showLockPill() {
        b.lockPill.isVisible = true
        handler.removeCallbacks(hideLockPill)
        handler.postDelayed(hideLockPill, 2_500)
    }

    private fun cycleAspect() {
        aspectIndex = (aspectIndex + 1) % aspectModes.size
        applyAspect()
    }

    private fun applyAspect() {
        aspectIndex = aspectIndex.coerceIn(aspectModes.indices)
        engine?.setAspectMode(aspectIndex)
        prefs.aspectIndex = aspectIndex
        b.btnAspect.text = aspectModes[aspectIndex]
        showToast(aspectModes[aspectIndex])
        showControls()
    }

    private fun setSpeed(s: Float) {
        speed = s
        engine?.rate = s
        b.btnSpeed.text = Format.speed(s)
    }

    // ------------------------------------------------------------------ side panel

    private fun setupPanel() {
        b.panelScrim.setOnClickListener { closePanel() }
        b.panelScrim.isFocusable = false
    }

    private fun preparePanel() {
        handler.removeCallbacks(hideControls)
        setControlsVisible(false)
        b.panelRoot.isVisible = true
        // Narrow screens (portrait): the panel takes most of the width.
        val maxW = (b.root.width * 0.92f).toInt()
        val wanted = (376 * resources.displayMetrics.density).toInt()
        b.panel.layoutParams = b.panel.layoutParams.apply { width = if (maxW in 1 until wanted) maxW else wanted }
    }

    private fun openPanel(tab: Tab) {
        panelTab = tab
        preparePanel()
        b.panelTabs.isVisible = true
        b.panelTitle.isVisible = false
        b.panelTabs.removeAllViews()
        val font = ResourcesCompat.getFont(this, R.font.inter_semibold)
        Tab.entries.forEach { t ->
            b.panelTabs.addView(TextView(this).apply {
                text = t.label
                gravity = android.view.Gravity.CENTER
                isSelected = t == panelTab
                setBackgroundResource(R.drawable.bg_tab)
                setTextColor(ContextCompat.getColorStateList(context, R.color.tab_text))
                textSize = 14f
                typeface = font
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                setOnClickListener { openPanel(t) }
            })
        }
        renderPanelTab()
    }

    private fun closePanel() {
        b.panelRoot.isVisible = false
        showControls()
    }

    private fun addOption(label: String, meta: String = "", selected: Boolean? = null, iconRes: Int = 0, onClick: () -> Unit) {
        val row = RowOptionBinding.inflate(layoutInflater, b.panelContent, false)
        row.label.text = label
        row.meta.text = meta
        if (selected != null) {
            row.radio.setImageResource(if (selected) R.drawable.radio_on else R.drawable.radio_off)
            if (selected) { row.root.setBackgroundResource(R.drawable.bg_row_selected); row.root.tag = SELECTED_ROW }
        } else {
            row.radio.isVisible = false
            row.label.setPadding(0, 0, 0, 0)
            (row.label.layoutParams as LinearLayout.LayoutParams).marginStart = 0
            if (iconRes != 0) {
                row.icon.isVisible = true
                row.icon.setImageResource(iconRes)
                (row.label.layoutParams as LinearLayout.LayoutParams).marginStart =
                    (12 * resources.displayMetrics.density).toInt()
                row.label.setTextColor(AppTheme.color(this, R.attr.ppAccentSoft))
            }
        }
        row.root.setOnClickListener { onClick() }
        b.panelContent.addView(row.root)
    }

    private fun setFooter(label: String?, valueMs: Long = 0, onChange: (Long) -> Unit = {}) {
        b.panelFooter.isVisible = label != null
        label ?: return
        b.footerLabel.text = label
        b.footerValue.text = String.format(Locale.US, "%+.1f s", valueMs / 1000f)
        b.footerMinus.setOnClickListener { onChange(-100) }
        b.footerPlus.setOnClickListener { onChange(100) }
    }

    private fun renderPanelTab() {
        b.panelContent.removeAllViews()
        when (panelTab) {
            Tab.AUDIO -> {
                val e = engine
                val tracks = e?.audioTracks().orEmpty()
                if (tracks.isEmpty()) addOption("No audio tracks") {}
                tracks.forEach { t ->
                    addOption(t.name, selected = t.selected) { e?.selectAudioTrack(t.id); handler.postDelayed({ renderPanelTab() }, 200) }
                }
                setFooter("Audio delay", audioDelayMs) { d -> changeDelay(audio = true, d) }
            }
            Tab.SUBTITLES -> {
                val e = engine
                e?.subtitleTracks().orEmpty().forEach { t ->
                    addOption(t.name, selected = t.selected) { e?.selectSubtitleTrack(t.id); handler.postDelayed({ renderPanelTab() }, 200) }
                }
                addOption("Load subtitle file (SRT, ASS, VTT…)", iconRes = R.drawable.ic_plus) {
                    runCatching { pickSubtitle.launch(arrayOf("*/*")) }
                        .onFailure { showToast(getString(R.string.no_file_picker)) }
                }
                setFooter("Subtitle delay", subtitleDelayMs) { d -> changeDelay(audio = false, d) }
            }
            Tab.SPEED -> {
                speeds.forEach { s ->
                    addOption("${s}×", if (s == 1f) "Normal" else "", selected = s == speed) {
                        setSpeed(s); renderPanelTab()
                    }
                }
                setFooter(null)
            }
        }
        focusPanel()
    }

    private fun openMorePanel() {
        preparePanel()
        b.panelTabs.isVisible = false
        b.panelTitle.isVisible = true
        b.panelTitle.text = "More"
        b.panelContent.removeAllViews()
        setFooter(null)
        val kind = engine?.kind
        addOption("Playback engine", if (kind == VideoEngine.Kind.EXO) "ExoPlayer" else "VLC") {
            fellBack = true
            switchEngine(null); closePanel()
        }
        if (kind == VideoEngine.Kind.VLC) {
            addOption("Decoder", if (hwDecoding) "Hardware" else "Software") { switchDecoder(); openMorePanel() }
        }
        addOption("Aspect ratio", aspectModes.getOrElse(aspectIndex) { "Fit" }) { cycleAspect(); openMorePanel() }
        addOption("Repeat this video", if (repeatOne) "On" else "Off") { repeatOne = !repeatOne; openMorePanel() }
        addOption("Media info") { showMediaInfo() }
        focusPanel()
    }

    /** Copies the picked file (SRT, ASS/SSA, VTT, SUB, SMI, TXT...) to cache so libVLC can read it. */
    private fun loadExternalSubtitle(uri: Uri) {
        lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    val name = MediaRepository.displayName(this@VideoPlayerActivity, uri)
                        .replace(Regex("[^A-Za-z0-9._-]"), "_")
                    val out = File(cacheDir, "subs").apply { mkdirs() }.resolve(name)
                    contentResolver.openInputStream(uri)?.use { input -> out.outputStream().use { input.copyTo(it) } }
                    out
                }.getOrNull()
            }
            externalSubtitle = file ?: externalSubtitle
            if (file != null && engine?.addSubtitle(file) == true) {
                showToast("Subtitle loaded")
                handler.postDelayed({ if (b.panelRoot.isVisible && panelTab == Tab.SUBTITLES) renderPanelTab() }, 600)
            } else if (file != null && engine?.kind == VideoEngine.Kind.EXO) {
                // ExoPlayer reads SRT/VTT/ASS/TTML; other formats (SUB, SMI, TXT...) need VLC.
                fellBack = true
                switchEngine("subtitle format")
                handler.postDelayed({ engine?.addSubtitle(file) }, 1_200)
            } else showToast("Could not load subtitle")
        }
    }

    private fun switchDecoder() {
        hwDecoding = !hwDecoding
        prefs.hardwareDecoding = hwDecoding
        val item = playlist.getOrNull(index) ?: return
        openMedia(item, resume = false, startAt = position.coerceAtLeast(0), forceKind = VideoEngine.Kind.VLC)
        showToast(if (hwDecoding) "Hardware decoding" else "Software decoding")
    }

    private fun showMediaInfo() {
        b.panelTitle.text = "Media info"
        b.panelContent.removeAllViews()
        val sb = StringBuilder()
        sb.append(playlist.getOrNull(index)?.title).append("\n\n")
        sb.append("Engine  ").append(if (engine?.kind == VideoEngine.Kind.EXO) "ExoPlayer" else "VLC").append('\n')
        sb.append("Duration  ").append(Format.time(length)).append('\n')
        sb.append("Decoder  ").append(engine?.decoderLabel ?: "-").append("\n\n")
        sb.append(engine?.mediaInfo().orEmpty())
        b.panelContent.addView(TextView(this).apply {
            text = sb.toString()
            setTextColor(getColor(R.color.text_soft))
            textSize = 14f
            setLineSpacing(0f, 1.3f)
            setTextIsSelectable(true)
        })
    }

    // ------------------------------------------------------------------ gestures

    private enum class Swipe { NONE, SEEK, BRIGHTNESS, VOLUME }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupGestures() {
        var swipe = Swipe.NONE
        var startX = 0f
        var startY = 0f
        var startTime = 0L
        var seekTarget = 0L
        var startBrightness = 0f
        var startVolumePercent = 0
        val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)

        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (locked) showLockPill()
                else if (controlsVisible) setControlsVisible(false) else showControls()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (locked) return true
                val w = b.root.width
                when {
                    e.x < w / 3f -> doubleTapSeek(forward = false)
                    e.x > w * 2 / 3f -> doubleTapSeek(forward = true)
                    else -> togglePlay()
                }
                return true
            }

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (locked || e1 == null) return false
                val totalDx = e2.x - startX
                val totalDy = e2.y - startY
                if (swipe == Swipe.NONE) {
                    // Ignore swipes starting at the screen edges (system gesture areas).
                    if (startY < b.root.height * 0.08f || startY > b.root.height * 0.92f) return false
                    swipe = when {
                        abs(totalDx) > abs(totalDy) && abs(totalDx) > 30 -> Swipe.SEEK
                        abs(totalDy) > 30 -> if (startX < b.root.width / 2f) Swipe.BRIGHTNESS else Swipe.VOLUME
                        else -> return false
                    }
                    // Settings › Gestures › Swipe chips
                    val allowed = when (swipe) {
                        Swipe.SEEK -> prefs.swipeSeek
                        Swipe.BRIGHTNESS -> prefs.swipeBrightness
                        Swipe.VOLUME -> prefs.swipeVolume
                        Swipe.NONE -> false
                    }
                    if (!allowed) { swipe = Swipe.NONE; return false }
                    handler.removeCallbacks(hideMeters)
                    if (controlsVisible) setControlsVisible(false)
                }
                when (swipe) {
                    Swipe.SEEK -> {
                        val len = length
                        if (len <= 0) return true
                        // Full screen width ≈ 2 minutes, scaled down for short clips.
                        val range = minOf(120_000L, len)
                        seekTarget = (startTime + (totalDx / b.root.width * range).toLong()).coerceIn(0, len)
                        val diff = seekTarget - startTime
                        b.seekBox.isVisible = true
                        b.seekTime.text = "${Format.time(seekTarget)} / ${Format.time(len)}"
                        b.seekDelta.text = (if (diff >= 0) "+" else "−") + Format.time(abs(diff))
                    }
                    Swipe.BRIGHTNESS -> {
                        val value = (startBrightness - totalDy / (b.root.height * 0.7f)).coerceIn(0.01f, 1f)
                        window.attributes = window.attributes.apply { screenBrightness = value }
                        b.brightnessBox.isVisible = true
                        b.brightnessBar.value = value * 100
                        b.brightnessText.text = "${(value * 100).toInt()}%"
                    }
                    Swipe.VOLUME -> {
                        // 0..100% = system volume, 100..200% = libVLC software boost.
                        val cap = prefs.maxVolumePercent
                        val percent = (startVolumePercent - totalDy / (b.root.height * 0.6f) * 100).toInt().coerceIn(0, cap)
                        if (percent <= 100) {
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, percent * maxVolume / 100, 0)
                            engine?.volume = 100
                        } else {
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, maxVolume, 0)
                            engine?.volume = percent
                        }
                        b.volumeBox.isVisible = true
                        b.volumeBar.max = cap.toFloat()
                        b.volumeBar.value = percent.toFloat()
                        b.volumeText.text = if (percent > 100) "Boost $percent%" else "$percent%"
                        b.volumeText.setTextColor(if (percent > 100) AppTheme.color(this@VideoPlayerActivity, R.attr.ppAccentSoft) else getColor(R.color.white))
                    }
                    Swipe.NONE -> Unit
                }
                return true
            }
        })

        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleEnd(d: ScaleGestureDetector) {
                if (locked) return
                // Pinch out = fill screen (crop), pinch in = fit.
                aspectIndex = if (d.scaleFactor > 1f) 1 else 0 // 1 = Crop, 0 = Fit (both engines)
                applyAspect()
            }
        })

        b.gestureLayer.setOnTouchListener { _, ev ->
            scaleDetector.onTouchEvent(ev)
            if (ev.pointerCount > 1) return@setOnTouchListener true
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    swipe = Swipe.NONE
                    startX = ev.x; startY = ev.y
                    startTime = position
                    startBrightness = window.attributes.screenBrightness.takeIf { it >= 0 }
                        ?: (android.provider.Settings.System.getInt(
                            contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS, 128
                        ) / 255f)
                    val sys = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / maxVolume
                    val v = engine?.volume ?: 100
                    startVolumePercent = if (v > 100) v else sys
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (swipe == Swipe.SEEK && length > 0) position = seekTarget
                    if (swipe != Swipe.NONE) {
                        handler.removeCallbacks(hideMeters)
                        handler.postDelayed(hideMeters, 500)
                    }
                    swipe = Swipe.NONE
                }
            }
            detector.onTouchEvent(ev)
        }
    }

    private fun doubleTapSeek(forward: Boolean) {
        seekBy(if (forward) prefs.skipMs else -prefs.skipMs)
        val box = if (forward) b.tapRight else b.tapLeft
        val text = if (forward) b.tapRightText else b.tapLeftText
        val hide = if (forward) hideTapRight else hideTapLeft
        // Repeated double taps add up: +10s, +20s, +30s...
        tapCount = if (box.isVisible) tapCount + 1 else 1
        text.text = (if (forward) "+" else "−") + "${tapCount * prefs.skipMs / 1000}s"
        box.isVisible = true
        handler.removeCallbacks(hide)
        handler.postDelayed(hide, 700)
    }

    private fun showToast(text: String) {
        b.toast.text = text
        b.toast.isVisible = true
        handler.removeCallbacks(hideToast)
        handler.postDelayed(hideToast, 1_400)
    }

    // ------------------------------------------------------------------ picture in picture

    private fun isInPip() = Build.VERSION.SDK_INT >= 24 && isInPictureInPictureMode

    private fun enterPip() {
        if (Build.VERSION.SDK_INT < 26) return
        runCatching { enterPictureInPictureMode(pipParams()) }
    }

    private fun pipParams(): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
        if (videoWidth > 0 && videoHeight > 0) {
            // Android only accepts ratios between 1:2.39 and 2.39:1.
            val ratio = (videoWidth.toFloat() / videoHeight).coerceIn(0.42f, 2.39f)
            builder.setAspectRatio(Rational((ratio * 1000).toInt(), 1000))
        }
        builder.setActions(listOf(pipAction()))
        if (Build.VERSION.SDK_INT >= 31) builder.setAutoEnterEnabled(prefs.autoPip && isPlaying)
        return builder.build()
    }

    private fun pipAction(): RemoteAction {
        val playing = isPlaying
        val pi = PendingIntent.getBroadcast(
            this, 0, Intent(ACTION_PIP_TOGGLE).setPackage(packageName),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return RemoteAction(
            Icon.createWithResource(this, if (playing) R.drawable.ic_pause else R.drawable.ic_play),
            if (playing) "Pause" else "Play", "Play/Pause", pi
        )
    }

    private fun updatePipParams() {
        if (Build.VERSION.SDK_INT >= 26) runCatching { setPictureInPictureParams(pipParams()) }
    }

    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION_PIP_TOGGLE) togglePlay()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            setControlsVisible(false)
            b.panelRoot.isVisible = false
            b.toast.isVisible = false
            ContextCompat.registerReceiver(
                this, pipReceiver, IntentFilter(ACTION_PIP_TOGGLE), ContextCompat.RECEIVER_NOT_EXPORTED
            )
        } else {
            runCatching { unregisterReceiver(pipReceiver) }
            if (lifecycle.currentState == androidx.lifecycle.Lifecycle.State.CREATED) {
                // PiP window was dismissed with the close button.
                saveProgress(); finish()
            } else showControls()
        }
    }

    // ------------------------------------------------------------------ audio focus / misc

    private fun requestFocus(): Boolean {
        val req = focusRequest ?: AudioFocusRequestCompat.Builder(AudioManagerCompat.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributesCompat.Builder()
                    .setUsage(AudioAttributesCompat.USAGE_MEDIA)
                    .setContentType(AudioAttributesCompat.CONTENT_TYPE_MOVIE).build()
            )
            .setOnAudioFocusChangeListener { change -> onFocusChange(change) }
            .build().also { focusRequest = it }
        return AudioManagerCompat.requestAudioFocus(audioManager, req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    // Calls/alarms (TRANSIENT): pause, then resume when they end. Notification sounds (DUCK):
    // play quieter for a moment. Another player starting (LOSS): pause and stay paused.
    private var resumeOnFocusGain = false
    private var duckedFrom = -1

    private fun onFocusChange(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                resumeOnFocusGain = false
                engine?.pause()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (isPlaying) {
                resumeOnFocusGain = true
                engine?.pause()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> if (duckedFrom < 0) {
                duckedFrom = engine?.volume ?: 100
                engine?.volume = (duckedFrom * 0.3f).toInt().coerceAtLeast(10)
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (duckedFrom >= 0) { engine?.volume = duckedFrom; duckedFrom = -1 }
                if (resumeOnFocusGain) {
                    resumeOnFocusGain = false
                    engine?.play()
                }
            }
        }
    }

    private fun abandonFocus() {
        focusRequest?.let { AudioManagerCompat.abandonAudioFocusRequest(audioManager, it) }
    }

    /**
     * The player draws edge to edge; pad the top/bottom bars, lock button and side panel by the
     * status bar, navigation bar and camera cutout so nothing sits underneath them. Uses the
     * insets "ignoring visibility" so the layout doesn't jump when the bars appear on a swipe.
     */
    private fun applySafeAreaPadding() {
        val top0 = b.topBar.paddingTop
        val bottom0 = b.bottomBar.paddingBottom
        val side0 = b.topBar.paddingLeft
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(b.root) { _, insets ->
            val bars = insets.getInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            b.topBar.setPadding(side0 + bars.left, top0 + bars.top, side0 + bars.right, b.topBar.paddingBottom)
            b.bottomBar.setPadding(side0 + bars.left, b.bottomBar.paddingTop, side0 + bars.right, bottom0 + bars.bottom)
            (b.lockPill.layoutParams as android.widget.FrameLayout.LayoutParams).apply {
                val m = (24 * resources.displayMetrics.density).toInt()
                setMargins(m + bars.left, m, m, m + bars.bottom)
            }
            b.panel.setPadding(b.panel.paddingLeft, top0 + bars.top, b.panel.paddingRight + bars.right, bottom0 + bars.bottom)
            (b.toast.layoutParams as android.widget.FrameLayout.LayoutParams).topMargin =
                bars.top + (100 * resources.displayMetrics.density).toInt()
            (b.seekBox.layoutParams as android.widget.FrameLayout.LayoutParams).topMargin =
                bars.top + (100 * resources.displayMetrics.density).toInt()
            insets
        }
    }

    private fun hideSystemUi() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    companion object {
        private const val SELECTED_ROW = "selected"
        private const val ACTION_PIP_TOGGLE = "com.powerplayer.PIP_TOGGLE"

        fun start(context: Context, items: List<MediaItem>, index: Int) {
            PlaylistHolder.put(items, index)
            context.startActivity(Intent(context, VideoPlayerActivity::class.java))
        }
    }
}
