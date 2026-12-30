package com.powerplayer.app.ui

import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.powerplayer.app.R
import com.powerplayer.app.data.DuplicateFinder
import com.powerplayer.app.data.MediaItem
import com.powerplayer.app.data.MediaRepository
import com.powerplayer.app.databinding.ActivityDuplicatesBinding
import com.powerplayer.app.databinding.ItemDupHeaderBinding
import com.powerplayer.app.databinding.ItemDuplicateBinding
import com.powerplayer.app.ui.library.setChips
import com.powerplayer.app.util.ArtLoader
import com.powerplayer.app.util.Format
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lists files whose titles match (see [DuplicateFinder]) and deletes the extra copies.
 * The best copy of each title (highest resolution, then largest) is suggested to keep; every
 * other copy starts ticked. At least one copy of each title is always kept.
 */
class DuplicatesActivity : AppCompatActivity() {

    private lateinit var b: ActivityDuplicatesBinding
    private var videoGroups: List<DuplicateFinder.Group> = emptyList()
    private var audioGroups: List<DuplicateFinder.Group> = emptyList()
    private var showVideos = true
    private val selected = mutableSetOf<Uri>()
    private val adapter = DupAdapter()

    private val deleter = MediaDeleter(this) { load() }

    override fun onCreate(savedInstanceState: Bundle?) {
        AppTheme.apply(this)
        super.onCreate(savedInstanceState)
        b = ActivityDuplicatesBinding.inflate(layoutInflater)
        setContentView(b.root)
        FocusRing.attach(this)
        b.btnBack.setOnClickListener { finish() }
        b.list.layoutManager = LinearLayoutManager(this)
        b.list.adapter = adapter
        b.btnDelete.setOnClickListener {
            val items = groups().flatMap { it.items }.filter { it.uri in selected }
            deleter.delete(items)
        }
        load()
    }

    private fun groups() = if (showVideos) videoGroups else audioGroups

    private fun load() {
        b.loading.isVisible = true
        lifecycleScope.launch {
            val repo = MediaRepository(this@DuplicatesActivity)
            val (v, a) = withContext(Dispatchers.Default) {
                DuplicateFinder.find(runCatching { repo.loadVideos() }.getOrDefault(emptyList())) to
                    DuplicateFinder.find(runCatching { repo.loadAudio() }.getOrDefault(emptyList()))
            }
            videoGroups = v
            audioGroups = a
            // Suggest deleting every copy except the best one.
            selected.clear()
            (v + a).forEach { g -> g.items.drop(1).forEach { selected += it.uri } }
            if (showVideos && v.isEmpty() && a.isNotEmpty()) showVideos = false
            b.loading.isVisible = false
            render()
        }
    }

    private fun render() {
        b.chips.setChips(
            listOf("Videos · ${videoGroups.size}", "Music · ${audioGroups.size}"), if (showVideos) 0 else 1
        ) { i -> showVideos = i == 0; render() }

        val gs = groups()
        val copies = gs.sumOf { it.items.size - 1 }
        b.summary.text = if (gs.isEmpty()) "" else
            "${gs.size} ${if (gs.size == 1) "title has" else "titles have"} copies ($copies extra). " +
                "The best-quality copy of each is kept."
        b.empty.isVisible = gs.isEmpty()
        adapter.rows = gs.flatMap { g -> listOf<Any>(g) + g.items.map { Row(it, g) } }
        adapter.notifyDataSetChanged()
        renderButton()
    }

    private fun renderButton() {
        val chosen = groups().flatMap { it.items }.filter { it.uri in selected }
        b.btnDelete.isVisible = groups().isNotEmpty()
        b.btnDelete.isEnabled = chosen.isNotEmpty()
        b.btnDelete.alpha = if (chosen.isEmpty()) 0.4f else 1f
        b.btnDelete.text = if (chosen.isEmpty()) "Select copies to delete" else
            "Delete ${chosen.size} ${if (chosen.size == 1) "copy" else "copies"} · ${Format.size(chosen.sumOf { it.sizeBytes })}"
    }

    private fun toggle(row: Row) {
        val uri = row.item.uri
        if (uri in selected) selected -= uri
        else {
            // Never delete every copy of a title.
            val remaining = row.group.items.count { it.uri !in selected }
            if (remaining <= 1) {
                Toast.makeText(this, "At least one copy is kept", Toast.LENGTH_SHORT).show()
                return
            }
            selected += uri
        }
        adapter.notifyDataSetChanged()
        renderButton()
    }

    private data class Row(val item: MediaItem, val group: DuplicateFinder.Group)

    private inner class DupAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var rows: List<Any> = emptyList()

        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = if (rows[position] is Row) 1 else 0

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inf = LayoutInflater.from(parent.context)
            return if (viewType == 1) FileVH(ItemDuplicateBinding.inflate(inf, parent, false))
            else HeaderVH(ItemDupHeaderBinding.inflate(inf, parent, false))
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (holder) {
                is HeaderVH -> {
                    val g = rows[position] as DuplicateFinder.Group
                    holder.b.title.text = g.label
                    holder.b.count.text = "${g.items.size} copies"
                }
                is FileVH -> bindFile(holder.b, rows[position] as Row)
            }
        }

        private fun bindFile(v: ItemDuplicateBinding, row: Row) {
            val item = row.item
            val isSelected = item.uri in selected
            val isBest = row.group.items.first().uri == item.uri
            v.title.text = if (item.isVideo) item.title else "${item.title}.${item.format.lowercase()}"
            v.meta.text = listOf(
                item.format, item.subtitle.takeIf { item.isVideo }.orEmpty(), Format.size(item.sizeBytes),
                Format.time(item.durationMs), item.folder,
            ).filter { it.isNotBlank() }.joinToString(" · ")
            v.check.isVisible = isSelected
            v.checkEmpty.isVisible = !isSelected
            v.keep.isVisible = !isSelected
            v.keep.text = if (isBest) "Keep · best" else getString(R.string.keep)
            v.title.alpha = if (isSelected) 0.6f else 1f
            if (item.isVideo) {
                v.thumb.setPadding(0, 0, 0, 0)
                v.thumb.scaleType = ImageView.ScaleType.CENTER_CROP
                Glide.with(v.thumb).load(item.uri).centerCrop().into(v.thumb)
            } else {
                Glide.with(v.thumb).clear(v.thumb)
                val pad = (14 * resources.displayMetrics.density).toInt()
                v.thumb.setPadding(pad, pad, pad, pad)
                v.thumb.scaleType = ImageView.ScaleType.CENTER_INSIDE
                v.thumb.setImageResource(R.drawable.ic_music_note_art)
                lifecycleScope.launch {
                    ArtLoader.load(this@DuplicatesActivity, item, 160)?.let {
                        v.thumb.setPadding(0, 0, 0, 0)
                        v.thumb.scaleType = ImageView.ScaleType.CENTER_CROP
                        v.thumb.setImageBitmap(it)
                    }
                }
            }
            v.row.contentDescription = "${v.title.text}, ${if (isSelected) "will be deleted" else "kept"}"
            v.row.setOnClickListener { toggle(row) }
        }
    }

    private class HeaderVH(val b: ItemDupHeaderBinding) : RecyclerView.ViewHolder(b.root)
    private class FileVH(val b: ItemDuplicateBinding) : RecyclerView.ViewHolder(b.root)
}
