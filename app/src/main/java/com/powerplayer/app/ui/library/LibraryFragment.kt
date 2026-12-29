package com.powerplayer.app.ui.library

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.powerplayer.app.R
import com.powerplayer.app.data.PlayerPrefs
import com.powerplayer.app.databinding.FragmentLibraryBinding
import com.powerplayer.app.ui.MainActivity
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Shared shell for the Videos and Music tabs: big title, search, list, empty state. */
abstract class LibraryFragment : Fragment() {

    private var _b: FragmentLibraryBinding? = null
    protected val b get() = _b!!
    protected val vm: LibraryViewModel by activityViewModels()
    protected lateinit var prefs: PlayerPrefs
    protected var query = ""
    protected val selection = Selection()

    private val backCallback = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (selection.active) endSelection() else onBack()
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        _b = FragmentLibraryBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        prefs = PlayerPrefs(requireContext())
        b.list.layoutManager = LinearLayoutManager(requireContext())
        b.swipeRefresh.setColorSchemeColors(com.powerplayer.app.ui.AppTheme.color(requireContext(), R.attr.ppAccent))
        b.swipeRefresh.setProgressBackgroundColorSchemeResource(R.color.surface)
        b.swipeRefresh.setOnRefreshListener { vm.load() }
        b.btnGrant.setOnClickListener { requestAccess() }

        b.btnSearch.setOnClickListener { setSearchOpen(true) }
        b.btnCloseSearch.setOnClickListener { setSearchOpen(false) }
        b.searchInput.doAfterTextChanged {
            query = it?.toString().orEmpty().trim()
            render()
        }
        setupSelectionBar()
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, backCallback)
        setup()

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { vm.loading.collect { b.swipeRefresh.isRefreshing = it } }
                launch { combine(vm.videos, vm.audio, vm.refreshTick) { _, _, _ -> }.collect { render() } }
            }
        }
    }

    private fun setSearchOpen(open: Boolean) {
        b.searchBar.isVisible = open
        val imm = requireContext().getSystemService(InputMethodManager::class.java)
        if (open) {
            b.searchInput.requestFocus()
            imm.showSoftInput(b.searchInput, 0)
        } else {
            b.searchInput.setText("")
            imm.hideSoftInputFromWindow(b.searchInput.windowToken, 0)
        }
    }

    /** Videos vs music need different permissions. */
    protected abstract val isVideoTab: Boolean

    private fun requestAccess() {
        val main = activity as? MainActivity ?: return
        if (isVideoTab) main.requestVideoPermission() else main.requestAudioPermission()
    }

    /** Shows the empty state, or a permission prompt when we can't see this tab's files. */
    protected fun showEmpty(empty: Boolean) {
        val main = activity as? MainActivity
        val granted = main == null || (if (isVideoTab) main.hasVideoPermission() else main.hasAudioPermission())
        val limited = isVideoTab && main?.hasLimitedVideoAccess() == true
        b.emptyView.isVisible = empty || !granted
        b.list.isFocusable = !empty // an empty list would swallow the remote's selection
        b.btnGrant.isVisible = !granted
        when {
            granted -> b.emptyText.setText(R.string.empty_list)
            limited -> {
                b.emptyText.setText(R.string.limited_video_access)
                b.btnGrant.setText(R.string.allow_all_videos)
            }
            else -> {
                b.emptyText.setText(R.string.permission_needed)
                b.btnGrant.setText(R.string.grant)
            }
        }
    }

    protected fun matches(vararg fields: String) =
        query.isBlank() || fields.any { it.contains(query, ignoreCase = true) }

    abstract fun setup()
    abstract fun render()

    // ------------------------------------------------------------------ back handling

    /** Extra back step a tab needs (e.g. leaving an open album). */
    protected open fun hasBackStep() = false
    protected open fun onBack() = Unit

    protected fun updateBack() {
        backCallback.isEnabled = selection.active || hasBackStep()
    }

    // ------------------------------------------------------------------ multi-select

    /** Items the list currently shows, in order (for "Select all"). */
    protected abstract fun selectableItems(): List<com.powerplayer.app.data.MediaItem>

    /** Redraw rows after the selection changed. */
    protected abstract fun refreshSelectionRows()

    protected open val canAddToPlaylist = false
    protected open fun showDetails(item: com.powerplayer.app.data.MediaItem) = Unit
    protected open val hasDetails = false

    private fun setupSelectionBar() {
        b.btnSelClose.setOnClickListener { endSelection() }
        b.btnSelAll.setOnClickListener {
            val all = selectableItems()
            if (selection.uris.size == all.size) selection.uris.clear()
            else { selection.uris.clear(); all.forEach { selection.uris += it.uri } }
            onSelectionChanged()
        }
        b.btnSelInfo.setOnClickListener { selectedItems().firstOrNull()?.let(::showDetails) }
        b.btnSelPlaylist.setOnClickListener {
            com.powerplayer.app.ui.PlaylistDialogs.addToPlaylist(requireContext(), selectedItems())
            endSelection()
        }
        b.btnSelShare.setOnClickListener { share(selectedItems()) }
        b.btnSelDelete.setOnClickListener { delete(selectedItems()) }
    }

    protected fun selectedItems() = selectableItems().filter { it.uri in selection.uris }

    /** Long-press: start selecting with this item, or toggle it if already selecting. */
    protected fun onItemLongPress(item: com.powerplayer.app.data.MediaItem) {
        if (!selection.active) {
            selection.active = true
            selection.uris.clear()
        }
        toggle(item)
    }

    /** Returns true when the tap was used by selection mode. */
    protected fun handleSelectionTap(item: com.powerplayer.app.data.MediaItem): Boolean {
        if (!selection.active) return false
        toggle(item)
        return true
    }

    private fun toggle(item: com.powerplayer.app.data.MediaItem) {
        if (!selection.uris.remove(item.uri)) selection.uris += item.uri
        if (selection.uris.isEmpty()) endSelection() else onSelectionChanged()
    }

    protected fun endSelection() {
        selection.active = false
        selection.uris.clear()
        onSelectionChanged()
    }

    private fun onSelectionChanged() {
        val n = selection.uris.size
        b.selectionBar.isVisible = selection.active
        b.header.isVisible = !selection.active
        b.selCount.text = "$n selected"
        b.btnSelInfo.isVisible = hasDetails && n == 1
        b.btnSelPlaylist.isVisible = canAddToPlaylist
        b.swipeRefresh.isEnabled = !selection.active
        updateBack()
        refreshSelectionRows()
    }

    protected fun share(items: List<com.powerplayer.app.data.MediaItem>) {
        if (items.isEmpty()) return
        val type = if (items.all { it.isVideo }) "video/*" else if (items.none { it.isVideo }) "audio/*" else "*/*"
        val intent = if (items.size == 1) android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            putExtra(android.content.Intent.EXTRA_STREAM, items[0].uri)
        } else android.content.Intent(android.content.Intent.ACTION_SEND_MULTIPLE).apply {
            putParcelableArrayListExtra(android.content.Intent.EXTRA_STREAM, ArrayList(items.map { it.uri }))
        }
        intent.type = type
        intent.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(android.content.Intent.createChooser(intent, null))
    }

    protected fun delete(items: List<com.powerplayer.app.data.MediaItem>) {
        (activity as? MainActivity)?.deleteMedia(items) { deleted -> if (deleted) endSelection() }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _b = null
    }
}
