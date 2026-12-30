package com.powerplayer.app.ui

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import android.widget.ImageView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.powerplayer.app.R
import com.powerplayer.app.data.LastMusicStore
import com.powerplayer.app.data.MediaItem
import com.powerplayer.app.data.MediaRepository
import com.powerplayer.app.data.PlayerPrefs
import com.powerplayer.app.databinding.ActivityMainBinding
import com.powerplayer.app.player.AudioPlaybackService
import com.powerplayer.app.player.AudioState
import com.powerplayer.app.ui.library.LibraryViewModel
import com.powerplayer.app.ui.library.MusicFragment
import com.powerplayer.app.ui.library.SettingsFragment
import com.powerplayer.app.ui.library.StreamsFragment
import com.powerplayer.app.ui.library.VideosFragment
import com.powerplayer.app.util.ArtLoader
import com.google.android.material.navigation.NavigationBarView
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class MainActivity : BaseActivity() {

    private lateinit var b: ActivityMainBinding
    private val vm: LibraryViewModel by viewModels()

    /** The tabs: a side menu on TVs, a bottom bar on phones. */
    private val side by lazy { Tv.isTv(this) }
    private val nav: NavigationBarView get() = if (side) b.sideNav else b.bottomNav

    private var service: AudioPlaybackService? = null
    private var bound = false
    private var miniJob: Job? = null
    private var miniItem: MediaItem? = null

    /** Uri of the track the background player is on; the music list highlights it. */
    val nowPlaying = MutableStateFlow<Uri?>(null)

    private val tabs = mapOf(
        R.id.nav_videos to "videos", R.id.nav_audio to "music",
        R.id.nav_streams to "streams", R.id.nav_settings to "settings",
    )

    private val mediaPermissions: Array<String>
        get() = if (Build.VERSION.SDK_INT >= 33)
            arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            vm.load(); vm.refreshTick.value++
        }

    private val openFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@registerForActivityResult
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        playUri(uri, contentResolver.getType(uri))
    }

    // ------------------------------------------------------------------ deleting files

    private val deleter = MediaDeleter(this) { keys ->
        vm.removeLocally(keys)
        vm.load()
    }

    /** Permanently deletes [items] (see [MediaDeleter]). [onDone] gets true if anything was deleted. */
    fun deleteMedia(items: List<MediaItem>, onDone: (Boolean) -> Unit = {}) = deleter.delete(items, onDone)

    /** Rescan after another screen (e.g. Duplicates) deleted files. */
    override fun onRestart() {
        super.onRestart()
        if (hasMediaPermission()) vm.load()
        vm.refreshTick.value++
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val s = (binder as AudioPlaybackService.LocalBinder).service
            service = s
            miniJob?.cancel()
            miniJob = lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) { s.state.collect(::renderMini) }
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            b.miniPlayer.isVisible = false
            nowPlaying.value = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val seasons = PlayerPrefs(this).seasonBackground
        AppTheme.apply(this, seasonBackground = seasons)
        super.onCreate(savedInstanceState)
        // The background also fills the area behind the status and navigation bars.
        if (seasons) WindowCompat.setDecorFitsSystemWindows(window, false)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.seasonBackground.isVisible = seasons
        FocusRing.attach(this)
        setupRemote()

        b.sideNav.isVisible = side
        b.bottomNav.isVisible = !side
        nav.setOnItemSelectedListener { switchTo(it.itemId); true }
        nav.setOnItemReselectedListener { }
        if (savedInstanceState == null) switchTo(R.id.nav_videos)

        b.miniPlayer.setOnClickListener { startActivity(Intent(this, AudioPlayerActivity::class.java)) }
        b.miniPlay.setOnClickListener { service?.togglePlay() }
        b.miniNext.setOnClickListener { service?.next() }

        if (hasMediaPermission()) vm.load()
        else permissionLauncher.launch(mediaPermissions + notificationPermission())
    }

    override fun onStart() {
        super.onStart()
        // Also when music was only played last time: the mini player offers to continue it.
        if (AudioPlaybackService.running || LastMusicStore(this).exists) bindAudio()
    }

    override fun onStop() {
        super.onStop()
        miniJob?.cancel()
        if (bound) { runCatching { unbindService(connection) }; bound = false }
        service = null
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (AudioPlaybackService.handleVolumeKey(event)) return true
        // Remote: Menu, or Left where there is nothing further left, jumps to the tabs, so
        // nobody has to scroll through a long list to reach them.
        if (event.action == KeyEvent.ACTION_DOWN && !b.root.isInTouchMode) {
            val focus = currentFocus
            if (event.keyCode == KeyEvent.KEYCODE_MENU) { focusTabs(); return true }
            if (focus != null && inTabs(focus) && stopAtTabsEdge(focus, event.keyCode)) return true
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && focus != null && focus !is EditText &&
                !inTabs(focus) && focus.focusSearch(View.FOCUS_LEFT).let { it == null || it == focus || inTabs(it) }
            ) { focusTabs(); return true }
        }
        return super.dispatchKeyEvent(event)
    }

    /**
     * At the ends of the tabs, stay there instead of jumping somewhere into the page. From the
     * bottom of the side menu, Down reaches the mini player without a long scroll.
     */
    private fun stopAtTabsEdge(focus: View, key: Int): Boolean {
        val direction = when (key) {
            KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (side) return false else View.FOCUS_RIGHT
            KeyEvent.KEYCODE_DPAD_UP -> if (side) View.FOCUS_UP else return false
            KeyEvent.KEYCODE_DPAD_DOWN -> if (side) View.FOCUS_DOWN else return false
            else -> return false
        }
        val next = focus.focusSearch(direction)
        if (next != null && inTabs(next)) return false
        if (direction == View.FOCUS_DOWN && b.miniPlayer.isVisible) b.miniPlayer.requestFocus()
        return true
    }

    /** Remote: Back goes from the content to the tabs first, and only then leaves the app. */
    private fun setupRemote() {
        val back = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() = focusTabs()
        }
        onBackPressedDispatcher.addCallback(this, back)
        fun update() {
            val focus = currentFocus
            back.isEnabled = focus != null && !b.root.isInTouchMode && !inTabs(focus)
        }
        b.root.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
            // Coming from the content: land on the open tab, not on whichever is nearest.
            if (old != null && new != null && !b.root.isInTouchMode && inTabs(new) && !inTabs(old) &&
                new.id != nav.selectedItemId) focusTabs()
            update()
        }
        b.root.viewTreeObserver.addOnTouchModeChangeListener { update() }
    }

    private fun focusTabs() {
        nav.findViewById<View>(nav.selectedItemId)?.requestFocus()
    }

    private fun inTabs(view: View): Boolean = generateSequence(view) { it.parent as? View }.any { it === nav }

    private fun bindAudio() {
        if (!bound) bound = bindService(Intent(this, AudioPlaybackService::class.java), connection, BIND_AUTO_CREATE)
    }

    fun onMusicStarted() = bindAudio()

    /** Selects a tab from code; the nav listener then swaps the fragment. */
    fun showTab(id: Int) {
        nav.selectedItemId = id
    }

    private fun switchTo(id: Int) {
        val tag = tabs[id] ?: return
        val fm = supportFragmentManager
        val tx = fm.beginTransaction().setReorderingAllowed(true)
        tabs.values.forEach { t -> fm.findFragmentByTag(t)?.let { if (t == tag) tx.show(it) else tx.hide(it) } }
        if (fm.findFragmentByTag(tag) == null) tx.add(R.id.container, createTab(tag), tag)
        tx.commit()
    }

    private fun createTab(tag: String): Fragment = when (tag) {
        "music" -> MusicFragment()
        "streams" -> StreamsFragment()
        "settings" -> SettingsFragment()
        else -> VideosFragment()
    }

    private fun notificationPermission(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray()

    fun hasMediaPermission() = mediaPermissions.any {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    fun requestMediaPermission() = permissionLauncher.launch(mediaPermissions)

    /** Full access to videos (not the Android 14 "selected photos and videos only" mode). */
    fun hasVideoPermission() = granted(
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE
    )

    fun hasAudioPermission() = granted(
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    )

    /** Android 14+: the user chose "Allow limited access" — we only see the videos they picked. */
    fun hasLimitedVideoAccess() = Build.VERSION.SDK_INT >= 34 && !hasVideoPermission() &&
        granted("android.permission.READ_MEDIA_VISUAL_USER_SELECTED")

    fun requestVideoPermission() = permissionLauncher.launch(
        if (Build.VERSION.SDK_INT >= 34) arrayOf(Manifest.permission.READ_MEDIA_VIDEO, "android.permission.READ_MEDIA_VISUAL_USER_SELECTED")
        else if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_VIDEO)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    )

    fun requestAudioPermission() = permissionLauncher.launch(
        if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_AUDIO) else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    )

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    fun openFilePicker() {
        runCatching { openFile.launch(arrayOf("video/*", "audio/*", "application/*")) }
            .onFailure { Toast.makeText(this, R.string.no_file_picker, Toast.LENGTH_LONG).show() }
    }

    private fun renderMini(st: AudioState) {
        val item = st.item
        b.miniPlayer.isVisible = item != null
        nowPlaying.value = item?.uri
        item ?: return
        b.miniTitle.text = item.title
        b.miniArtist.text = item.artist.ifEmpty { getString(R.string.unknown_artist) }
        b.miniPlay.setImageResource(if (st.isPlaying) R.drawable.ic_pause else R.drawable.ic_play)
        b.miniProgress.progress = if (st.lengthMs > 0) (st.positionMs * 1000 / st.lengthMs).toInt() else 0
        if (item != miniItem) {
            miniItem = item
            b.miniArt.setPadding(dp(10), dp(10), dp(10), dp(10))
            b.miniArt.scaleType = ImageView.ScaleType.CENTER_INSIDE
            b.miniArt.setImageResource(R.drawable.ic_music_note_art)
            lifecycleScope.launch {
                ArtLoader.load(this@MainActivity, item, 128)?.let {
                    b.miniArt.setPadding(0, 0, 0, 0)
                    b.miniArt.scaleType = ImageView.ScaleType.CENTER_CROP
                    b.miniArt.setImageBitmap(it)
                }
            }
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun playUri(uri: Uri, mime: String?) {
        val isAudio = mime?.startsWith("audio/") == true
        val item = MediaRepository.fromUri(this, uri, isVideo = !isAudio)
        if (isAudio) {
            AudioPlaybackService.playQueue(this, listOf(item), 0)
            bindAudio()
            startActivity(Intent(this, AudioPlayerActivity::class.java))
        } else {
            VideoPlayerActivity.start(this, listOf(item), 0)
        }
    }
}
