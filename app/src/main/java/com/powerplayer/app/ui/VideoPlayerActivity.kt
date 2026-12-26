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
import com.powerplayer.app.player.OpenedMedia
import com.powerplayer.app.player.PlaylistHolder
import com.powerplayer.app.player.VlcEngine
import com.powerplayer.app.util.Format
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import java.io.File
import java.util.Locale
import kotlin.math.abs

class VideoPlayerActivity : AppCompatActivity() {

    private lateinit var b: ActivityVideoPlayerBinding
    private lateinit var player: MediaPlayer
    private lateinit var prefs: PlayerPrefs
    private lateinit var audioManager: AudioManager
    private val handler = Handler(Looper.getMainLooper())

    private var playlist: List<MediaItem> = emptyList()
    private var index = 0
    private var opened: OpenedMedia? = null
    private var hwDecoding = true
    private var triedSoftwareFallback = false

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

    private val aspectModes = listOf(
        MediaPlayer.ScaleType.SURFACE_BEST_FIT to "Fit",
        MediaPlayer.ScaleType.SURFACE_FIT_SCREEN to "Crop",
        MediaPlayer.ScaleType.SURFACE_FILL to "Stretch",
        MediaPlayer.ScaleType.SURFACE_16_9 to "16:9",
        MediaPlayer.ScaleType.SURFACE_4_3 to "4:3",
        MediaPlayer.ScaleType.SURFACE_ORIGINAL to "100%",
    )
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
        prefs = PlayerPrefs(this)
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        hwDecoding = prefs.hardwareDecoding
        aspectIndex = prefs.aspectIndex.coerceIn(aspectModes.indices)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemUi()

        player = MediaPlayer(VlcEngine.get(this))
        player.setEventListener(::onPlayerEvent)
        player.videoScale = aspectModes[aspectIndex].first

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
        if (!player.vlcVout.areViewsAttached()) {
            player.attachViews(b.videoLayout, null, true, USE_TEXTURE_VIEW)
        }
        player.videoScale = aspectModes[aspectIndex].first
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
            } else player.pause()
            saveProgress()
        }
    }

    override fun onStop() {
        super.onStop()
        saveProgress()
        if (!inBackground && !isInPip()) player.pause()
        player.detachViews()
    }

    /** Settings › "Play in background": the sound keeps going when you leave the player. */
    private fun keepPlayingInBackground() =
        prefs.playInBackground && !isFinishing && (player.isPlaying || resumeOnFocusGain || inBackground)

    /** True while the sound plays on after leaving the player (BackgroundVideoService running). */
    private var inBackground = false

    private val backgroundController = object : BackgroundVideoService.Controller {
        override val isPlaying get() = player.isPlaying
        override val title get() = playlist.getOrNull(index)?.title ?: getString(R.string.app_name)
        override fun togglePlay() {
            handler.post { this@VideoPlayerActivity.togglePlay() }
        }
        override fun stopFromNotification() {
            handler.post { player.pause(); saveProgress(); finish() }
        }
    }

    override fun onDestroy() {
        if (BackgroundVideoService.controller === backgroundController) BackgroundVideoService.stop(this)
        handler.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(pipReceiver) }
        abandonFocus()
        player.setEventListener(null)
        player.stop()
        player.release()
        opened?.close()
        super.onDestroy()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Home while a video plays -> keep watching in a floating window (Android 12+ does this itself).
        if (prefs.autoPip && player.isPlaying && Build.VERSION.SDK_INT in 26..30) enterPip()
    }

    // ------------------------------------------------------------------ loading

    private fun loadCurrent() {
        val item = playlist.getOrNull(index) ?: return
        triedSoftwareFallback = false
        openMedia(item, resume = prefs.resumeEnabled)
    }

    private fun openMedia(item: MediaItem, resume: Boolean, startAt: Long = -1) {
        player.stop()
        opened?.close()
        b.title.text = item.title
        b.btnPrev.alpha = if (index > 0) 1f else 0.35f
        b.btnNext.alpha = if (index < playlist.lastIndex) 1f else 0.35f
        b.seekBar.progress = 0
        b.position.text = Format.time(0)
        b.duration.text = Format.time(item.durationMs)
        videoWidth = item.width; videoHeight = item.height; videoCodec = ""
        renderBadges()
        // Turn the screen BEFORE the video surface is created: rotating afterwards made hardware
        // decoders draw stretched, blurry or green frames.
        val rotating = applyOrientationFor(item.width, item.height)

        val media = try {
            VlcEngine.open(this, item.uri, hwDecoding)
        } catch (e: Exception) {
            showToast("${getString(R.string.playback_error)}: ${e.message}")
            return
        }
        opened = media

        // Settings › Subtitles
        val subScale = when (prefs.subtitleSize) { 0 -> 75; 2 -> 140; else -> 100 }
        media.media.addOption(":sub-text-scale=$subScale")
        com.powerplayer.app.ui.library.SettingsFragment.SUB_LANGUAGES.getOrNull(prefs.subtitleLanguage)?.let {
            media.media.addOption(":sub-language=${it.second}")
        }
        subtitlesChosen = false

        val resumeAt = if (startAt >= 0) startAt else if (resume) prefs.position(key(item)) else 0
        if (resumeAt > 0) {
            media.media.addOption(":start-time=${resumeAt / 1000.0}")
            if (startAt < 0) showToast(getString(R.string.resume_from, Format.time(resumeAt)))
        }
        player.media = media.media
        media.media.release()

        startPending = true
        handler.removeCallbacks(startPlayback)
        if (rotating) handler.postDelayed(startPlayback, 900) // safety net if no rotation arrives
        else startPlayback.run()
        player.setEqualizer(com.powerplayer.app.player.VlcEngine.equalizer(prefs.eqPreset))
        updatePipParams()
        showControls()
    }

    /** Settings › "Turn on subtitles automatically": pick the preferred language, else the first track. */
    private var subtitlesChosen = false

    private fun applyDefaultSubtitles() {
        if (subtitlesChosen) return
        val tracks = player.spuTracks ?: return
        val real = tracks.filter { it.id != -1 }
        if (real.isEmpty()) return
        subtitlesChosen = true
        if (!prefs.subtitlesAuto) { player.setSpuTrack(-1); return }
        if (player.spuTrack != -1) return
        val codes = com.powerplayer.app.ui.library.SettingsFragment.SUB_LANGUAGES
            .getOrNull(prefs.subtitleLanguage)?.second?.split(',').orEmpty()
        val names = listOfNotNull(com.powerplayer.app.ui.library.SettingsFragment.SUB_LANGUAGES
            .getOrNull(prefs.subtitleLanguage)?.first?.lowercase())
        val pick = real.firstOrNull { t -> val n = t.name.lowercase(); codes.any { "[$it]" in n } || names.any { it in n } }
            ?: real.first()
        player.setSpuTrack(pick.id)
    }

    private fun key(item: MediaItem) = item.uri.toString()

    /** Requests the video's orientation; returns true if the screen still has to rotate. */
    private fun applyOrientationFor(w: Int, h: Int): Boolean {
        if (orientationLocked || locked || w <= 0 || h <= 0) return false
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
        if (requestFocus()) player.play()
        player.rate = speed
    }

    /** After a rotation, give libVLC a fresh surface of the new size (keeps the picture sharp). */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (isInPip()) return
        if (startPending) {
            // Rotation finished before playback began: start now, at the right size.
            handler.removeCallbacks(startPlayback)
            b.videoLayout.post(startPlayback)
            return
        }
        b.videoLayout.post { refreshVideoSurface() }
    }

    private var lastSurfaceSize = 0L

    private fun refreshVideoSurface() {
        if (!player.vlcVout.areViewsAttached()) return
        val size = (b.root.width.toLong() shl 32) or b.root.height.toLong()
        if (size == lastSurfaceSize) return
        lastSurfaceSize = size
        player.detachViews()
        player.attachViews(b.videoLayout, null, true, USE_TEXTURE_VIEW)
        player.videoScale = aspectModes[aspectIndex].first
        // A hardware decoder shows garbage on a new surface until the next keyframe (can be
        // 10 s). Seeking to where we are makes it restart cleanly from the previous keyframe.
        handler.postDelayed({
            if (player.isSeekable && player.hasMedia()) player.time = player.time
        }, 150)
    }

    private fun saveProgress() {
        val item = playlist.getOrNull(index) ?: return
        if (player.hasMedia() && player.length > 0) prefs.savePosition(key(item), player.time, player.length)
    }

    private fun playNext(auto: Boolean = false) {
        if (index < playlist.lastIndex) {
            saveProgress(); index++; loadCurrent()
        } else if (auto) {
            finish()
        }
    }

    private fun playPrevious() {
        if (player.time > 5_000 || index == 0) { player.time = 0; return }
        saveProgress(); index--; loadCurrent()
    }

    // ------------------------------------------------------------------ libVLC events

    private fun onPlayerEvent(event: MediaPlayer.Event) {
        when (event.type) {
            MediaPlayer.Event.Buffering -> b.buffering.isVisible = event.buffering < 100f
            MediaPlayer.Event.Playing -> {
                b.buffering.isVisible = false
                b.btnPlay.setImageResource(R.drawable.ic_pause)
                b.btnPlay.contentDescription = "Pause"
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                updatePipParams()
                if (inBackground) BackgroundVideoService.refresh()
            }
            MediaPlayer.Event.Paused, MediaPlayer.Event.Stopped -> {
                b.btnPlay.setImageResource(R.drawable.ic_play)
                b.btnPlay.contentDescription = "Play"
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                updatePipParams()
                if (inBackground) BackgroundVideoService.refresh()
            }
            MediaPlayer.Event.LengthChanged -> {
                b.seekBar.max = event.lengthChanged.toInt()
                b.duration.text = Format.time(event.lengthChanged)
            }
            MediaPlayer.Event.TimeChanged -> {
                if (!userSeeking) {
                    b.seekBar.progress = event.timeChanged.toInt()
                    b.position.text = Format.time(event.timeChanged)
                }
                // Adaptive streams change resolution while playing: refresh the badge now and then.
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastTrackCheck > 4_000) { lastTrackCheck = now; refreshVideoInfo() }
            }
            MediaPlayer.Event.Vout -> if (event.voutCount > 0) onVideoOutput()
            MediaPlayer.Event.ESAdded, MediaPlayer.Event.ESSelected -> handler.postDelayed({ applyDefaultSubtitles() }, 300)
            MediaPlayer.Event.EndReached -> {
                playlist.getOrNull(index)?.let { prefs.savePosition(key(it), 0, 0) }
                handler.post { if (repeatOne) loadCurrent() else playNext(auto = true) }
            }
            MediaPlayer.Event.EncounteredError -> handler.post { onPlaybackError() }
        }
    }

    private var lastTrackCheck = 0L

    private fun refreshVideoInfo() {
        val track = player.currentVideoTrack ?: return
        if (track.width == videoWidth && track.height == videoHeight && videoCodec.isNotEmpty()) return
        if (track.width > 0 && track.height > 0) {
            videoWidth = track.width; videoHeight = track.height
            videoCodec = codecName(track.codec)
            renderBadges()
        }
    }

    private fun onVideoOutput() {
        val track = player.currentVideoTrack ?: return
        var w = track.width
        var h = track.height
        if (track.orientation == IMedia.VideoTrack.Orientation.LeftBottom ||
            track.orientation == IMedia.VideoTrack.Orientation.RightTop
        ) { val t = w; w = h; h = t }
        if (track.sarDen > 0 && track.sarNum > 0) w = w * track.sarNum / track.sarDen
        videoWidth = w; videoHeight = h
        videoCodec = codecName(track.codec)
        renderBadges()
        applyOrientationFor(w, h)
        updatePipParams()
    }

    /** libVLC reports either a FourCC ("h264") or a description ("H264 - MPEG-4 AVC (part 10)"). */
    private fun codecName(raw: String?): String {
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
        badges += if (hwDecoding) "HW" else "SW"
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

    private fun onPlaybackError() {
        val item = playlist.getOrNull(index) ?: return
        // Some hardware decoders choke on exotic streams; retry once with pure software decoding.
        if (hwDecoding && !triedSoftwareFallback) {
            triedSoftwareFallback = true
            hwDecoding = false
            showToast("Switched to software decoding")
            openMedia(item, resume = false, startAt = player.time.coerceAtLeast(0))
            return
        }
        b.buffering.isVisible = false
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.playback_error)
            .setMessage(item.title)
            .setPositiveButton(if (index < playlist.lastIndex) "Next" else "Close") { _, _ ->
                if (index < playlist.lastIndex) playNext() else finish()
            }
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
        b.btnAspect.text = aspectModes[aspectIndex].second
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
                player.time = sb.progress.toLong()
                showControls()
            }
        })
    }

    private fun togglePlay() {
        resumeOnFocusGain = false
        if (player.isPlaying) player.pause()
        else if (player.playerState == IMedia.State.Ended) loadCurrent()
        else if (requestFocus()) player.play()
    }

    private fun seekBy(deltaMs: Long) {
        val len = player.length
        val target = (player.time + deltaMs).let { if (len > 0) it.coerceIn(0, len) else it.coerceAtLeast(0) }
        player.time = target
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
        setControlsVisible(true)
        handler.removeCallbacks(hideControls)
        handler.postDelayed(hideControls, 3_500)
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
        player.videoScale = aspectModes[aspectIndex].first
        prefs.aspectIndex = aspectIndex
        b.btnAspect.text = aspectModes[aspectIndex].second
        showToast(aspectModes[aspectIndex].second)
        showControls()
    }

    private fun setSpeed(s: Float) {
        speed = s
        player.rate = s
        b.btnSpeed.text = String.format(Locale.US, "%.2g×", s)
    }

    // ------------------------------------------------------------------ side panel

    private fun setupPanel() {
        b.panelScrim.setOnClickListener { closePanel() }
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
            if (selected) row.root.setBackgroundResource(R.drawable.bg_row_selected)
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
                val tracks = player.audioTracks ?: emptyArray()
                if (tracks.isEmpty()) addOption("No audio tracks") {}
                tracks.forEach { t ->
                    val name = if (t.id == -1) "Off" else t.name.ifBlank { "Track ${t.id}" }
                    addOption(name, selected = t.id == player.audioTrack) {
                        player.setAudioTrack(t.id); renderPanelTab()
                    }
                }
                setFooter("Audio delay", audioDelayMs) { d ->
                    audioDelayMs = (audioDelayMs + d).coerceIn(-10_000, 10_000)
                    player.audioDelay = audioDelayMs * 1000
                    renderPanelTab()
                }
            }
            Tab.SUBTITLES -> {
                val tracks = player.spuTracks ?: emptyArray()
                if (tracks.isEmpty()) addOption("Off", selected = true) {}
                tracks.forEach { t ->
                    val name = if (t.id == -1) "Off" else t.name.ifBlank { "Track ${t.id}" }
                    addOption(name, selected = t.id == player.spuTrack) {
                        player.setSpuTrack(t.id); renderPanelTab()
                    }
                }
                addOption("Load subtitle file (SRT, ASS, VTT…)", iconRes = R.drawable.ic_plus) {
                    pickSubtitle.launch(arrayOf("*/*"))
                }
                setFooter("Subtitle delay", subtitleDelayMs) { d ->
                    subtitleDelayMs = (subtitleDelayMs + d).coerceIn(-30_000, 30_000)
                    player.spuDelay = subtitleDelayMs * 1000
                    renderPanelTab()
                }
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
    }

    private fun openMorePanel() {
        preparePanel()
        b.panelTabs.isVisible = false
        b.panelTitle.isVisible = true
        b.panelTitle.text = "More"
        b.panelContent.removeAllViews()
        setFooter(null)
        addOption("Decoder", if (hwDecoding) "Hardware" else "Software") { switchDecoder(); openMorePanel() }
        addOption("Aspect ratio", aspectModes[aspectIndex].second) { cycleAspect(); openMorePanel() }
        addOption("Repeat this video", if (repeatOne) "On" else "Off") { repeatOne = !repeatOne; openMorePanel() }
        addOption("Media info") { showMediaInfo() }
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
            if (file != null && player.addSlave(IMedia.Slave.Type.Subtitle, Uri.fromFile(file), true)) {
                showToast("Subtitle loaded")
                handler.postDelayed({ if (b.panelRoot.isVisible && panelTab == Tab.SUBTITLES) renderPanelTab() }, 600)
            } else showToast("Could not load subtitle")
        }
    }

    private fun switchDecoder() {
        hwDecoding = !hwDecoding
        prefs.hardwareDecoding = hwDecoding
        triedSoftwareFallback = true
        val item = playlist.getOrNull(index) ?: return
        openMedia(item, resume = false, startAt = player.time.coerceAtLeast(0))
        showToast(if (hwDecoding) "Hardware decoding" else "Software decoding")
    }

    private fun showMediaInfo() {
        b.panelTitle.text = "Media info"
        b.panelContent.removeAllViews()
        val media = player.media
        val sb = StringBuilder()
        sb.append(playlist.getOrNull(index)?.title).append("\n\n")
        sb.append("Duration  ").append(Format.time(player.length)).append('\n')
        sb.append("Decoder  ").append(if (hwDecoding) "Hardware" else "Software").append("\n\n")
        if (media != null) {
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
        }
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
                        val len = player.length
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
                            player.volume = 100
                        } else {
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, maxVolume, 0)
                            player.volume = percent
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
                val target = if (d.scaleFactor > 1f) MediaPlayer.ScaleType.SURFACE_FIT_SCREEN
                else MediaPlayer.ScaleType.SURFACE_BEST_FIT
                aspectIndex = aspectModes.indexOfFirst { it.first == target }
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
                    startTime = player.time
                    startBrightness = window.attributes.screenBrightness.takeIf { it >= 0 }
                        ?: (android.provider.Settings.System.getInt(
                            contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS, 128
                        ) / 255f)
                    val sys = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / maxVolume
                    startVolumePercent = if (player.volume > 100) player.volume else sys
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (swipe == Swipe.SEEK && player.length > 0) player.time = seekTarget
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
        if (Build.VERSION.SDK_INT >= 31) builder.setAutoEnterEnabled(prefs.autoPip && player.isPlaying)
        return builder.build()
    }

    private fun pipAction(): RemoteAction {
        val playing = player.isPlaying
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
                player.pause()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (player.isPlaying) {
                resumeOnFocusGain = true
                player.pause()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> if (duckedFrom < 0) {
                duckedFrom = player.volume
                player.volume = (duckedFrom * 0.3f).toInt().coerceAtLeast(10)
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (duckedFrom >= 0) { player.volume = duckedFrom; duckedFrom = -1 }
                if (resumeOnFocusGain) {
                    resumeOnFocusGain = false
                    player.play()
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
                bars.top + (112 * resources.displayMetrics.density).toInt()
            (b.seekBox.layoutParams as android.widget.FrameLayout.LayoutParams).topMargin =
                bars.top + (112 * resources.displayMetrics.density).toInt()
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
        private const val ACTION_PIP_TOGGLE = "com.powerplayer.PIP_TOGGLE"

        /** SurfaceView is faster; flip to true if a device draws video above the controls. */
        private const val USE_TEXTURE_VIEW = false

        fun start(context: Context, items: List<MediaItem>, index: Int) {
            PlaylistHolder.put(items, index)
            context.startActivity(Intent(context, VideoPlayerActivity::class.java))
        }
    }
}
