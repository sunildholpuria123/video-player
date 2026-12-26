package com.powerplayer.app.ui.library

import android.os.Bundle
import android.view.View
import android.widget.PopupMenu
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.ConcatAdapter
import com.powerplayer.app.R
import com.powerplayer.app.data.MediaItem
import com.powerplayer.app.data.PlaylistStore
import com.powerplayer.app.databinding.ItemMusicHeaderBinding
import com.powerplayer.app.player.AudioPlaybackService
import com.powerplayer.app.ui.MainActivity
import com.powerplayer.app.ui.PlaylistDialogs
import kotlinx.coroutines.launch

class MusicFragment : LibraryFragment() {

    private enum class Mode(val label: String) {
        SONGS("Songs"), ALBUMS("Albums"), ARTISTS("Artists"), PLAYLISTS("Playlists"), FOLDERS("Folders")
    }

    private lateinit var header: ItemMusicHeaderBinding
    private lateinit var headerAdapter: SingleViewAdapter
    private lateinit var songAdapter: SongAdapter
    private lateinit var groupAdapter: GroupAdapter
    private lateinit var playlists: PlaylistStore
    private var mode = Mode.SONGS
    private var openGroup: MediaGroup? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        playlists = PlaylistStore.get(requireContext())
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { (activity as? MainActivity)?.nowPlaying?.collect { songAdapter.playingUri = it } }
                launch { playlists.playlists.collect { render() } }
            }
        }
    }

    override val isVideoTab = false

    override fun setup() {
        b.title.setText(R.string.audio)
        b.btnExtra.setImageResource(R.drawable.ic_more)
        b.btnExtra.contentDescription = "Playlist options"
        b.btnExtra.isVisible = false
        b.btnExtra.setOnClickListener { openGroup?.let { showPlaylistMenu(it, b.btnExtra) } }
        b.btnBack.setOnClickListener { closeGroup() }

        header = ItemMusicHeaderBinding.inflate(layoutInflater, b.list, false)
        header.btnShuffle.setOnClickListener { playSongs(visibleSongs(), shuffle = true) }
        header.btnPlayAll.setOnClickListener { playSongs(visibleSongs(), shuffle = false) }
        headerAdapter = SingleViewAdapter(header.root)

        songAdapter = SongAdapter(viewLifecycleOwner.lifecycleScope, selection,
            onClick = { item, index -> if (!handleSelectionTap(item)) playSongs(visibleSongs(), startIndex = index) },
            onMore = ::showSongMenu,
            onLongClick = ::onItemLongPress)
        groupAdapter = GroupAdapter(
            onClick = ::onGroupClick,
            onLongClick = { g -> if (g.id > 0) showPlaylistMenu(g, b.title) },
        )
        b.list.adapter = ConcatAdapter(headerAdapter, songAdapter, groupAdapter)
    }

    private fun onGroupClick(g: MediaGroup) {
        if (g.id == MediaGroup.NEW_PLAYLIST) {
            PlaylistDialogs.promptName(requireContext(), "New playlist", button = "Create") { name ->
                val p = playlists.create(name)
                openGroup = playlistGroup(p.id)
                render()
                toast("Created ${p.name}. Add songs with ⋮ › Add to playlist")
            }
            return
        }
        openGroup = g
        render()
    }

    private fun closeGroup() {
        openGroup = null
        render()
    }

    override fun hasBackStep() = openGroup != null
    override fun onBack() = closeGroup()
    override val canAddToPlaylist = true
    override fun selectableItems() = if (openGroup != null || mode == Mode.SONGS) visibleSongs() else emptyList()
    override fun refreshSelectionRows() = songAdapter.notifyItemRangeChanged(0, songAdapter.itemCount)

    // ------------------------------------------------------------------ data

    private fun byUri(): Map<String, MediaItem> = vm.audio.value.associateBy { it.uri.toString() }

    private fun favouritesGroup() = MediaGroup(
        "Favourites", vm.audio.value.filter { prefs.isFavorite(it.uri.toString()) },
        R.drawable.ic_heart, id = MediaGroup.FAVOURITES,
    )

    private fun playlistGroup(id: Long): MediaGroup? {
        val p = playlists.get(id) ?: return null
        val map = byUri()
        return MediaGroup(p.name, p.uris.mapNotNull { map[it] }, R.drawable.ic_queue, id = p.id)
    }

    /** Keeps an open playlist in step with edits (add / remove / rename). */
    private fun refreshOpenPlaylist() {
        val g = openGroup ?: return
        openGroup = when {
            g.id > 0 -> playlistGroup(g.id)
            g.id == MediaGroup.FAVOURITES -> favouritesGroup()
            else -> g
        }
    }

    private fun visibleSongs(): List<MediaItem> {
        val base = openGroup?.items ?: vm.audio.value
        return base.filter { matches(it.title, it.artist, it.album) }
    }

    private fun groups(): List<MediaGroup> {
        val audio = vm.audio.value
        if (mode == Mode.PLAYLISTS) {
            val map = byUri()
            val user = playlists.playlists.value.map { p ->
                MediaGroup(p.name, p.uris.mapNotNull { map[it] }, R.drawable.ic_queue, id = p.id)
            }.filter { matches(it.name) }
            val newRow = MediaGroup("New playlist", emptyList(), R.drawable.ic_plus, id = MediaGroup.NEW_PLAYLIST,
                meta = "Make a list of songs to play together")
            return listOf(newRow, favouritesGroup()) + user
        }
        val (key, icon) = when (mode) {
            Mode.ALBUMS -> Pair({ m: MediaItem -> m.album.ifBlank { "Unknown album" } }, R.drawable.ic_album)
            Mode.ARTISTS -> Pair({ m: MediaItem -> m.artist.ifBlank { getString(R.string.unknown_artist) } }, R.drawable.ic_person)
            else -> Pair({ m: MediaItem -> m.folder.ifBlank { "Internal storage" } }, R.drawable.ic_folder)
        }
        return audio.groupBy(key).map { (name, items) -> MediaGroup(name, items, icon) }
            .filter { matches(it.name) }
            .sortedBy { it.name.lowercase() }
    }

    // ------------------------------------------------------------------ render

    override fun render() {
        if (view == null || !::header.isInitialized) return
        refreshOpenPlaylist()
        val group = openGroup
        val inGroup = group != null
        updateBack()
        b.btnBack.isVisible = inGroup
        b.btnExtra.isVisible = group != null && group.id > 0
        b.title.text = group?.name ?: getString(R.string.audio)
        header.chipsScroll.isVisible = !inGroup
        header.chips.setChips(Mode.entries.map { it.label }, mode.ordinal) { i ->
            mode = Mode.entries[i]; openGroup = null; if (selection.active) endSelection(); render()
        }

        val noLibrary = vm.audio.value.isEmpty()
        // Playlists work even before any music is found, so the header stays for that tab.
        headerAdapter.visible = !noLibrary || mode == Mode.PLAYLISTS || inGroup
        if (inGroup || mode == Mode.SONGS) {
            val songs = visibleSongs()
            header.playButtons.isVisible = songs.isNotEmpty()
            songAdapter.submitList(songs)
            groupAdapter.submitList(emptyList())
            if (inGroup && songs.isEmpty() && query.isBlank()) {
                showEmptyMessage(
                    if (group!!.id == MediaGroup.FAVOURITES) "Tap ♡ on the player to add favourites"
                    else "No songs yet. Use ⋮ › Add to playlist on any song."
                )
            } else showEmpty(noLibrary)
        } else {
            header.playButtons.isVisible = false
            songAdapter.submitList(emptyList())
            groupAdapter.submitList(groups())
            if (mode == Mode.PLAYLISTS) showEmptyMessage(null) else showEmpty(noLibrary)
        }
    }

    private fun showEmptyMessage(text: String?) {
        b.btnGrant.isVisible = false
        b.emptyView.isVisible = text != null
        if (text != null) b.emptyText.text = text
    }

    // ------------------------------------------------------------------ actions

    private fun playSongs(list: List<MediaItem>, startIndex: Int = 0, shuffle: Boolean = false) {
        if (list.isEmpty()) return
        val queue = if (shuffle) list.shuffled() else list
        AudioPlaybackService.playQueue(requireContext(), queue, if (shuffle) 0 else startIndex)
        (activity as? MainActivity)?.onMusicStarted()
    }

    private fun showSongMenu(item: MediaItem, anchor: View) {
        val fav = prefs.isFavorite(item.uri.toString())
        val inPlaylist = openGroup?.takeIf { it.id > 0 }
        PopupMenu(requireContext(), anchor).apply {
            menu.add(0, 1, 0, "Play")
            menu.add(0, 2, 1, "Play next")
            menu.add(0, 5, 2, "Add to playlist…")
            if (inPlaylist != null) menu.add(0, 6, 3, "Remove from this playlist")
            menu.add(0, 3, 4, if (fav) "Remove from favourites" else "Add to favourites")
            menu.add(0, 4, 5, "Share")
            menu.add(0, 7, 6, "Delete from phone")
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> playSongs(listOf(item))
                    2 -> if (AudioPlaybackService.playNext(item)) toast("Plays next") else playSongs(listOf(item))
                    3 -> { prefs.toggleFavorite(item.uri.toString()); render() }
                    4 -> share(listOf(item))
                    5 -> PlaylistDialogs.addToPlaylist(requireContext(), listOf(item))
                    6 -> inPlaylist?.let { g -> playlists.remove(g.id, item.uri.toString()) }
                    7 -> delete(listOf(item))
                }
                true
            }
            show()
        }
    }

    private fun showPlaylistMenu(g: MediaGroup, anchor: View) {
        PopupMenu(requireContext(), anchor).apply {
            menu.add(0, 1, 0, "Play")
            menu.add(0, 2, 1, "Rename")
            menu.add(0, 3, 2, "Delete playlist")
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> playSongs(g.items)
                    2 -> PlaylistDialogs.promptName(requireContext(), "Rename playlist", g.name) { name ->
                        playlists.rename(g.id, name)
                    }
                    3 -> PlaylistDialogs.confirmDelete(requireContext(), g.name) {
                        playlists.delete(g.id)
                        if (openGroup?.id == g.id) openGroup = null
                        render()
                    }
                }
                true
            }
            show()
        }
    }

    private fun toast(msg: String) = Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
}
