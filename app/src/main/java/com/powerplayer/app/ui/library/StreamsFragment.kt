package com.powerplayer.app.ui.library

import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import com.powerplayer.app.data.MediaRepository
import com.powerplayer.app.data.PlayerPrefs
import com.powerplayer.app.databinding.FragmentStreamsBinding
import com.powerplayer.app.databinding.RowStreamBinding
import com.powerplayer.app.ui.MainActivity
import com.powerplayer.app.ui.VideoPlayerActivity

class StreamsFragment : Fragment() {

    private var _b: FragmentStreamsBinding? = null
    private val b get() = _b!!
    private lateinit var prefs: PlayerPrefs

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, s: Bundle?): View {
        _b = FragmentStreamsBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        prefs = PlayerPrefs(requireContext())
        b.btnPlayUrl.setOnClickListener { playTyped() }
        b.urlInput.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_GO) { playTyped(); true } else false
        }
        b.btnOpenFile.setOnClickListener { (activity as? MainActivity)?.openFilePicker() }
    }

    override fun onResume() {
        super.onResume()
        renderRecent()
    }

    private fun playTyped() {
        val text = b.urlInput.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) { b.urlInput.error = "Enter a link"; return }
        play(if (text.contains("://")) text else "https://$text")
    }

    private fun play(url: String) {
        prefs.addRecentStream(url)
        val uri = Uri.parse(url)
        VideoPlayerActivity.start(requireContext(), listOf(MediaRepository.fromUri(requireContext(), uri, true)), 0)
    }

    private fun renderRecent() {
        val recent = prefs.recentStreams
        b.recentTitle.isVisible = recent.isNotEmpty()
        b.recentList.removeAllViews()
        recent.forEach { url ->
            val row = RowStreamBinding.inflate(layoutInflater, b.recentList, false)
            row.url.text = url
            row.root.setOnClickListener { play(url) }
            row.btnRemove.setOnClickListener {
                prefs.recentStreams = prefs.recentStreams.filter { it != url }
                renderRecent()
            }
            b.recentList.addView(row.root)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _b = null
    }
}
