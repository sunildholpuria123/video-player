package com.powerplayer.app.ui.library

import androidx.core.view.isVisible
import androidx.recyclerview.widget.ConcatAdapter
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.powerplayer.app.R
import com.powerplayer.app.data.MediaItem
import com.powerplayer.app.databinding.ItemVideosHeaderBinding
import com.powerplayer.app.ui.MainActivity
import com.powerplayer.app.ui.VideoPlayerActivity
import com.powerplayer.app.util.Format

class VideosFragment : LibraryFragment() {

    private lateinit var header: ItemVideosHeaderBinding
    private lateinit var videoAdapter: VideoAdapter
    private lateinit var resumeAdapter: ResumeAdapter
    private lateinit var headerAdapter: SingleViewAdapter
    private var folder: String? = null   // null = All

    private val sortNames = listOf("Recent", "Name", "Size", "Duration", "Folder")

    override val isVideoTab = true

    override fun setup() {
        b.title.setText(R.string.videos)
        b.btnExtra.setOnClickListener { (activity as? MainActivity)?.showTab(R.id.nav_streams) }

        header = ItemVideosHeaderBinding.inflate(layoutInflater, b.list, false)
        resumeAdapter = ResumeAdapter(prefs) { play(listOf(it), it) }
        header.resumeList.adapter = resumeAdapter
        header.btnSort.setOnClickListener { showSort() }

        videoAdapter = VideoAdapter(prefs, selection,
            onClick = { if (!handleSelectionTap(it)) play(currentList(), it) },
            onLongClick = ::onItemLongPress)
        headerAdapter = SingleViewAdapter(header.root)
        b.list.adapter = ConcatAdapter(headerAdapter, videoAdapter)
    }

    override fun onResume() {
        super.onResume()
        // Coming back from the player: positions changed.
        if (::videoAdapter.isInitialized) { render(); videoAdapter.notifyDataSetChanged() }
    }

    private fun currentList(): List<MediaItem> {
        val all = vm.videos.value
        val filtered = all.filter { (folder == null || it.folder == folder) && matches(it.title, it.folder) }
        return when (prefs.videoSort) {
            1 -> filtered.sortedBy { it.title.lowercase() }
            2 -> filtered.sortedByDescending { it.sizeBytes }
            3 -> filtered.sortedByDescending { it.durationMs }
            4 -> filtered.sortedWith(compareBy({ it.folder.lowercase() }, { it.title.lowercase() }))
            else -> filtered.sortedByDescending { it.dateAdded }
        }
    }

    override fun render() {
        if (_bindingGone()) return
        val all = vm.videos.value
        // Folder chips: "All" + the folders with the most videos.
        val folders = all.groupingBy { it.folder }.eachCount().entries
            .filter { it.key.isNotBlank() }.sortedByDescending { it.value }.take(10).map { it.key }
        if (folder != null && folder !in folders) folder = null
        header.chips.setChips(listOf("All") + folders, if (folder == null) 0 else folders.indexOf(folder) + 1) { i ->
            folder = if (i == 0) null else folders[i - 1]
            render()
        }

        val resume = if (query.isBlank() && folder == null) all
            .filter { prefs.position(it.uri.toString()) > 0 }
            .sortedByDescending { prefs.lastPlayed(it.uri.toString()) }
            .take(10) else emptyList()
        header.resumeSection.isVisible = resume.isNotEmpty()
        resumeAdapter.submitList(resume)

        val list = currentList()
        header.listTitle.text = "${getString(R.string.all_videos)}  ·  ${list.size}"
        header.btnSort.text = sortNames[prefs.videoSort.coerceIn(sortNames.indices)]
        videoAdapter.submitList(list)
        headerAdapter.visible = all.isNotEmpty()
        showEmpty(all.isEmpty())
    }

    private fun _bindingGone() = view == null || !::header.isInitialized

    private fun play(list: List<MediaItem>, item: MediaItem) {
        VideoPlayerActivity.start(requireContext(), list, list.indexOf(item).coerceAtLeast(0))
    }

    private fun showSort() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.sort)
            .setSingleChoiceItems(sortNames.toTypedArray(), prefs.videoSort) { d, i ->
                prefs.videoSort = i; render(); d.dismiss()
            }.show()
    }

    override val hasDetails = true

    override fun selectableItems() = currentList()

    override fun refreshSelectionRows() = videoAdapter.notifyItemRangeChanged(0, videoAdapter.itemCount)

    override fun showDetails(item: MediaItem) {
        val msg = buildString {
            append("Format: ").append(item.format.ifEmpty { "?" }).append('\n')
            if (item.subtitle.isNotBlank()) append("Resolution: ").append(item.subtitle).append('\n')
            append("Duration: ").append(Format.time(item.durationMs)).append('\n')
            append("Size: ").append(Format.size(item.sizeBytes)).append('\n')
            append("Folder: ").append(item.folder)
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(item.title)
            .setMessage(msg)
            .setPositiveButton(R.string.play) { _, _ -> play(listOf(item), item) }
            .setNeutralButton("Share") { _, _ -> share(listOf(item)) }
            .setNegativeButton("Delete") { _, _ -> delete(listOf(item)) }
            .show()
    }
}
