package com.powerplayer.app.ui

import android.animation.ValueAnimator
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.IBinder
import android.view.KeyEvent
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.palette.graphics.Palette
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.powerplayer.app.R
import com.powerplayer.app.data.MediaItem
import com.powerplayer.app.data.MediaRepository
import com.powerplayer.app.data.PlayerPrefs
import com.powerplayer.app.databinding.ActivityAudioPlayerBinding
import com.powerplayer.app.player.AudioPlaybackService
import com.powerplayer.app.player.AudioState
import com.powerplayer.app.util.ArtLoader
import com.powerplayer.app.util.Format
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AudioPlayerActivity : AppCompatActivity() {

    private lateinit var b: ActivityAudioPlayerBinding
    private lateinit var prefs: PlayerPrefs
    private var service: AudioPlaybackService? = null
    private var collectJob: Job? = null
    private var userSeeking = false
    private var lastItem: MediaItem? = null
    private var lastError: String? = null
    private var bgColor = DEFAULT_BG

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val s = (binder as AudioPlaybackService.LocalBinder).service
            service = s
            collectJob?.cancel()
            collectJob = lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) { s.state.collect(::render) }
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        AppTheme.apply(this)
        super.onCreate(savedInstanceState)
        b = ActivityAudioPlayerBinding.inflate(layoutInflater)
        setContentView(b.root)
        FocusRing.attach(this)
        b.btnPlay.post { if (!b.root.isInTouchMode) b.btnPlay.requestFocus() } // remote: start on Play
        prefs = PlayerPrefs(this)
        b.title.isSelected = true // marquee

        b.btnBack.setOnClickListener { finish() }
        b.btnPlay.setOnClickListener { service?.togglePlay() }
        b.btnNext.setOnClickListener { service?.next() }
        b.btnPrev.setOnClickListener { service?.previous() }
        b.btnShuffle.setOnClickListener { service?.toggleShuffle() }
        b.btnRepeat.setOnClickListener { service?.cycleRepeat() }
        b.btnQueue.setOnClickListener { showQueue() }
        b.toolQueue.setOnClickListener { showQueue() }
        b.toolSpeed.setOnClickListener { showSpeedDialog() }
        b.toolSleep.setOnClickListener { showSleepTimer() }
        b.toolEq.setOnClickListener { showEqualizer() }
        b.btnFavorite.setOnClickListener {
            val item = lastItem ?: return@setOnClickListener
            val fav = prefs.toggleFavorite(item.uri.toString())
            renderFavorite(fav)
            Toast.makeText(this, if (fav) "Added to favourites" else "Removed from favourites", Toast.LENGTH_SHORT).show()
        }
        // Long-press the heart: add this track to a playlist.
        b.btnFavorite.setOnLongClickListener {
            lastItem?.let { PlaylistDialogs.addToPlaylist(this, listOf(it)) }
            true
        }
        b.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser) b.position.text = Format.time(p.toLong())
            }
            override fun onStartTrackingTouch(sb: SeekBar) { userSeeking = true }
            override fun onStopTrackingTouch(sb: SeekBar) {
                userSeeking = false
                service?.seekTo(sb.progress.toLong())
            }
        })
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** Opened from a file manager / browser: play that single file. */
    private fun handleIntent(intent: Intent) {
        val uri = intent.data ?: return
        AudioPlaybackService.playQueue(this, listOf(MediaRepository.fromUri(this, uri, isVideo = false)), 0)
        intent.data = null
    }

    override fun onStart() {
        super.onStart()
        bindService(Intent(this, AudioPlaybackService::class.java), connection, Context.BIND_AUTO_CREATE)
    }

    override fun onStop() {
        super.onStop()
        collectJob?.cancel()
        unbindService(connection)
        service = null
    }

    private val seekRepeat = KeyRepeat()

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (AudioPlaybackService.handleVolumeKey(event)) return true
        // Remote on the seek bar: Left/Right move 10 seconds.
        val back = event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT
        if (b.seekBar.isFocused && (back || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            if (event.action == KeyEvent.ACTION_DOWN && seekRepeat.accept(event)) service?.let {
                it.seekTo((it.state.value.positionMs + if (back) -10_000 else 10_000).coerceAtLeast(0))
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun render(st: AudioState) {
        val item = st.item
        b.title.text = item?.title ?: getString(R.string.app_name)
        b.artist.text = item?.artist?.ifEmpty { getString(R.string.unknown_artist) } ?: ""
        b.quality.text = st.quality.ifEmpty { item?.format.orEmpty() }
        b.source.text = if (st.queueSize > 1) "Queue · ${st.queueSize} tracks" else "Single track"
        if (item != lastItem) {
            lastItem = item
            renderFavorite(item != null && prefs.isFavorite(item.uri.toString()))
            loadArt(item)
        }
        b.btnPlay.setImageResource(if (st.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        b.btnPlay.contentDescription = if (st.isPlaying) "Pause" else "Play"
        if (!userSeeking) {
            b.seekBar.max = st.lengthMs.toInt().coerceAtLeast(1)
            b.seekBar.progress = st.positionMs.toInt()
            b.position.text = Format.time(st.positionMs)
        }
        b.duration.text = Format.time(st.lengthMs)

        val accent = AppTheme.color(this, R.attr.ppAccent)
        val soft = Color.parseColor("#C9B8AE")
        b.btnShuffle.imageTintList = android.content.res.ColorStateList.valueOf(if (st.shuffle) accent else soft)
        b.btnRepeat.imageTintList = android.content.res.ColorStateList.valueOf(if (st.repeatMode == 0) soft else accent)
        b.btnRepeat.setImageResource(if (st.repeatMode == 2) R.drawable.ic_repeat_one else R.drawable.ic_repeat)

        b.toolSpeedValue.text = Format.speed(st.speed)
        b.toolEqValue.text = service?.equalizerPresets?.getOrNull(st.eqPreset) ?: "Off"
        b.toolQueueValue.text = "${(service?.upNext()?.size ?: 1) - 1}"
        if (st.sleepAtMs > 0) {
            val left = (st.sleepAtMs - System.currentTimeMillis()).coerceAtLeast(0)
            b.toolSleepValue.text = Format.time(left)
            b.sleepInfo.isVisible = true
            b.sleepInfo.text = "Stops in ${Format.time(left)}"
        } else {
            b.toolSleepValue.text = "Off"
            b.sleepInfo.isVisible = false
        }
        if (st.error != null && st.error != lastError) Toast.makeText(this, st.error, Toast.LENGTH_SHORT).show()
        lastError = st.error
    }

    private fun renderFavorite(fav: Boolean) {
        b.btnFavorite.setImageResource(if (fav) R.drawable.ic_heart_filled else R.drawable.ic_heart)
        b.btnFavorite.imageTintList = android.content.res.ColorStateList.valueOf(
            if (fav) AppTheme.color(this, R.attr.ppAccent) else getColor(R.color.text))
    }

    /** Album art, and a dark background tinted from it (the warm brown in the design). */
    private fun loadArt(item: MediaItem?) {
        b.art.scaleType = ImageView.ScaleType.CENTER_INSIDE
        b.art.setImageResource(R.drawable.ic_music_note_art)
        b.art.setPadding(dp(96), dp(96), dp(96), dp(96))
        // Wide screens leave little room for the cover: keep the note inside it.
        b.art.post {
            if (b.art.scaleType == ImageView.ScaleType.CENTER_INSIDE && b.art.height in 1 until dp(320)) {
                val p = b.art.height / 4
                b.art.setPadding(p, p, p, p)
            }
        }
        item ?: return animateBg(DEFAULT_BG)
        lifecycleScope.launch {
            val bmp = ArtLoader.load(this@AudioPlayerActivity, item)
            if (lastItem != item) return@launch
            if (bmp == null) { animateBg(DEFAULT_BG); return@launch }
            b.art.setPadding(0, 0, 0, 0)
            b.art.scaleType = ImageView.ScaleType.CENTER_CROP
            b.art.setImageBitmap(bmp)
            animateBg(backgroundFrom(bmp))
        }
    }

    private suspend fun backgroundFrom(bmp: Bitmap): Int = withContext(Dispatchers.Default) {
        val swatch = Palette.from(bmp).maximumColorCount(12).generate().let { it.vibrantSwatch ?: it.dominantSwatch }
        val base = swatch?.rgb ?: return@withContext DEFAULT_BG
        // Keep it very dark so white text stays readable.
        ColorUtils.blendARGB(base, Color.BLACK, 0.82f)
    }

    private fun animateBg(to: Int) {
        val from = bgColor
        bgColor = to
        ValueAnimator.ofArgb(from, to).apply {
            duration = 400
            addUpdateListener {
                val c = it.animatedValue as Int
                b.root.setBackgroundColor(c)
                window.statusBarColor = c
                window.navigationBarColor = c
            }
        }.start()
    }

    private fun showQueue() {
        val s = service ?: return
        val upNext = s.upNext()
        val labels = upNext.drop(1).take(100).map { "${it.title}  ·  ${it.artist.ifEmpty { getString(R.string.unknown_artist) }}" }
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.up_next))
            .apply {
                if (labels.isEmpty()) setMessage("Nothing queued after this track")
                else setItems(labels.toTypedArray()) { _, i -> s.playUpcoming(i + 1) }
            }
            .setPositiveButton("Save queue as playlist") { _, _ ->
                PlaylistDialogs.promptName(this, "Save queue as playlist", button = "Save") { name ->
                    val p = com.powerplayer.app.data.PlaylistStore.get(this)
                        .create(name, s.queueItems.map { it.uri.toString() })
                    Toast.makeText(this, "Saved ${p.name} · ${p.uris.size} tracks", Toast.LENGTH_SHORT).show()
                }
            }
            .setNeutralButton("Add this track to…") { _, _ ->
                lastItem?.let { PlaylistDialogs.addToPlaylist(this, listOf(it)) }
            }
            .show()
    }

    private fun showSpeedDialog() {
        val speeds = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f)
        val current = service?.state?.value?.speed ?: 1f
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.speed)
            .setSingleChoiceItems(speeds.map { "${it}×" }.toTypedArray(), speeds.indexOfFirst { it == current }) { d, i ->
                service?.setSpeed(speeds[i]); d.dismiss()
            }.show()
    }

    private fun showSleepTimer() {
        val minutes = intArrayOf(0, 5, 10, 15, 30, 45, 60, 90, 120)
        val labels = minutes.map { if (it == 0) "Off" else "$it minutes" }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.sleep_timer)
            .setItems(labels) { _, i -> service?.setSleepTimer(minutes[i]) }
            .show()
    }

    private fun showEqualizer() {
        val s = service ?: return
        val names = listOf("Off") + s.equalizerPresets
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.equalizer)
            .setSingleChoiceItems(names.toTypedArray(), s.state.value.eqPreset + 1) { d, i ->
                s.setEqualizerPreset(i - 1); d.dismiss()
            }.show()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private val DEFAULT_BG = Color.parseColor("#1A110D")
    }
}
