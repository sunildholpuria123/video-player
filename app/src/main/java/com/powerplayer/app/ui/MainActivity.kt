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
import android.widget.ImageView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.powerplayer.app.R
import com.powerplayer.app.data.MediaItem
import com.powerplayer.app.data.MediaRepository
import com.powerplayer.app.databinding.ActivityMainBinding
import com.powerplayer.app.player.AudioPlaybackService
import com.powerplayer.app.player.AudioState
import com.powerplayer.app.ui.library.LibraryViewModel
import com.powerplayer.app.ui.library.MusicFragment
import com.powerplayer.app.ui.library.SettingsFragment
import com.powerplayer.app.ui.library.StreamsFragment
import com.powerplayer.app.ui.library.VideosFragment
import com.powerplayer.app.util.ArtLoader
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private val vm: LibraryViewModel by viewModels()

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

    private var pendingDelete: List<MediaItem> = emptyList()
    private var pendingDeleteDone: ((Boolean) -> Unit)? = null

    /** Android 10+ system prompt ("Allow Power Player to delete…?"). */
    private val deletePrompt =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                // Android 11+: the system already deleted them. Android 10: we now have access, so retry.
                if (Build.VERSION.SDK_INT >= 30) finishDelete(pendingDelete) else deleteDirectly(pendingDelete)
            } else finishDelete(emptyList())
        }

    /** Android 7–9: deleting needs the storage write permission. */
    private val writePermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) deleteDirectly(pendingDelete)
            else {
                android.widget.Toast.makeText(this, "Storage permission is needed to delete files", android.widget.Toast.LENGTH_LONG).show()
                finishDelete(emptyList())
            }
        }

    /**
     * Permanently deletes [items] from the device, then forgets them everywhere in the app
     * (playlists, favourites, resume positions, the music queue). [onDone] gets true if anything was deleted.
     */
    fun deleteMedia(items: List<MediaItem>, onDone: (Boolean) -> Unit = {}) {
        if (items.isEmpty()) return
        pendingDelete = items
        pendingDeleteDone = onDone
        if (Build.VERSION.SDK_INT >= 30) {
            // The system dialog is the confirmation, so no extra dialog of our own.
            val request = android.provider.MediaStore.createDeleteRequest(contentResolver, items.map { it.uri })
            deletePrompt.launch(androidx.activity.result.IntentSenderRequest.Builder(request.intentSender).build())
            return
        }
        val what = if (items.size == 1) "\"${items[0].title}\"" else "${items.size} files"
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("Delete $what?")
            .setMessage("This permanently removes ${if (items.size == 1) "it" else "them"} from your phone.")
            .setPositiveButton("Delete") { _, _ ->
                if (Build.VERSION.SDK_INT < 29 && ContextCompat.checkSelfPermission(
                        this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
                ) writePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                else deleteDirectly(items)
            }
            .setNegativeButton(R.string.cancel) { _, _ -> finishDelete(emptyList()) }
            .show()
    }

    private fun deleteDirectly(items: List<MediaItem>) {
        val deleted = mutableListOf<MediaItem>()
        for (item in items) {
            try {
                if (contentResolver.delete(item.uri, null, null) > 0) deleted += item
            } catch (e: SecurityException) {
                // Android 10: files made by other apps need the user's OK first.
                if (Build.VERSION.SDK_INT == 29 && e is android.app.RecoverableSecurityException) {
                    pendingDelete = items - deleted.toSet()
                    if (deleted.isNotEmpty()) cleanUpAfterDelete(deleted)
                    deletePrompt.launch(
                        androidx.activity.result.IntentSenderRequest.Builder(e.userAction.actionIntent.intentSender).build()
                    )
                    return
                }
            }
        }
        finishDelete(deleted)
    }

    private fun finishDelete(deleted: List<MediaItem>) {
        if (deleted.isNotEmpty()) {
            cleanUpAfterDelete(deleted)
            android.widget.Toast.makeText(
                this, if (deleted.size == 1) "Deleted" else "Deleted ${deleted.size} files", android.widget.Toast.LENGTH_SHORT
            ).show()
        }
        pendingDeleteDone?.invoke(deleted.isNotEmpty())
        pendingDeleteDone = null
        pendingDelete = emptyList()
    }

    private fun cleanUpAfterDelete(deleted: List<MediaItem>) {
        val keys = deleted.map { it.uri.toString() }.toSet()
        val prefs = com.powerplayer.app.data.PlayerPrefs(this)
        keys.forEach(prefs::forget)
        com.powerplayer.app.data.PlaylistStore.get(this).removeEverywhere(keys)
        AudioPlaybackService.onMediaDeleted(keys)
        vm.removeLocally(keys)
        vm.load()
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
        AppTheme.apply(this)
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        b.bottomNav.setOnItemSelectedListener { switchTo(it.itemId); true }
        b.bottomNav.setOnItemReselectedListener { }
        if (savedInstanceState == null) switchTo(R.id.nav_videos)

        b.miniPlayer.setOnClickListener { startActivity(Intent(this, AudioPlayerActivity::class.java)) }
        b.miniPlay.setOnClickListener { service?.togglePlay() }
        b.miniNext.setOnClickListener { service?.next() }

        if (hasMediaPermission()) vm.load()
        else permissionLauncher.launch(mediaPermissions + notificationPermission())
    }

    override fun onStart() {
        super.onStart()
        if (AudioPlaybackService.running) bindAudio()
    }

    override fun onStop() {
        super.onStop()
        miniJob?.cancel()
        if (bound) { runCatching { unbindService(connection) }; bound = false }
        service = null
    }

    private fun bindAudio() {
        if (!bound) bound = bindService(Intent(this, AudioPlaybackService::class.java), connection, 0)
    }

    fun onMusicStarted() = bindAudio()

    /** Selects a tab from code; the nav listener then swaps the fragment. */
    fun showTab(id: Int) {
        b.bottomNav.selectedItemId = id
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

    fun openFilePicker() = openFile.launch(arrayOf("video/*", "audio/*", "application/*"))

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
