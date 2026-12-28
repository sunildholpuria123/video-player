package com.powerplayer.app.ui.library

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.powerplayer.app.R
import com.powerplayer.app.data.MediaItem
import com.powerplayer.app.data.PlayerPrefs
import com.powerplayer.app.databinding.ItemGroupBinding
import com.powerplayer.app.databinding.ItemResumeBinding
import com.powerplayer.app.databinding.ItemSongBinding
import com.powerplayer.app.databinding.ItemVideoBinding
import com.powerplayer.app.util.ArtLoader
import com.powerplayer.app.util.Format
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private val MEDIA_DIFF = object : DiffUtil.ItemCallback<MediaItem>() {
    override fun areItemsTheSame(a: MediaItem, b: MediaItem) = a.uri == b.uri
    override fun areContentsTheSame(a: MediaItem, b: MediaItem) = a == b
}

/** Fills a row of pill chips; the selected one is orange. */
fun LinearLayout.setChips(labels: List<String>, selected: Int, onPick: (Int) -> Unit) {
    removeAllViews()
    labels.forEachIndexed { i, label ->
        val chip = TextView(context, null, 0, R.style.Chip).apply {
            text = label
            isSelected = i == selected
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, (36 * resources.displayMetrics.density).toInt()
            ).apply { marginEnd = (8 * resources.displayMetrics.density).toInt() }
            setOnClickListener { onPick(i) }
        }
        addView(chip)
    }
}

/** Wraps a single pre-built view (list headers) for ConcatAdapter. */
class SingleViewAdapter(private val view: View) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    var visible = true
        set(v) { if (field != v) { field = v; if (v) notifyItemInserted(0) else notifyItemRemoved(0) } }

    override fun getItemCount() = if (visible) 1 else 0
    override fun getItemViewType(position: Int) = view.hashCode()
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        (view.parent as? ViewGroup)?.removeView(view)
        view.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        return object : RecyclerView.ViewHolder(view) {}
    }
    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
}

/** Multi-select state shared by a fragment and its list adapter (long-press to start). */
class Selection {
    val uris = linkedSetOf<android.net.Uri>()
    var active = false
    fun isSelected(item: MediaItem) = active && item.uri in uris
}

/** Highlights a selected row with the accent tint; otherwise restores the normal ripple. */
private fun View.paintSelected(selected: Boolean) {
    if (selected) setBackgroundColor(com.powerplayer.app.ui.AppTheme.color(context, R.attr.ppAccentTint))
    else {
        val tv = android.util.TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
        setBackgroundResource(tv.resourceId)
    }
}

// ------------------------------------------------------------------ videos

class VideoAdapter(
    private val prefs: PlayerPrefs,
    private val selection: Selection,
    private val onClick: (MediaItem) -> Unit,
    private val onLongClick: (MediaItem) -> Unit,
) : ListAdapter<MediaItem, VideoAdapter.VH>(MEDIA_DIFF) {

    class VH(val b: ItemVideoBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(ItemVideoBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(h: VH, position: Int) {
        val item = getItem(position)
        h.b.title.text = item.title
        h.b.duration.text = Format.time(item.durationMs)
        h.b.duration.isVisible = item.durationMs > 0
        h.b.badge.text = item.format.ifEmpty { "VIDEO" }
        h.b.meta.text = listOf(item.subtitle, Format.size(item.sizeBytes)).filter { it.isNotBlank() }.joinToString(" · ")
        Glide.with(h.b.thumb).load(item.uri).centerCrop().into(h.b.thumb)
        val pos = prefs.position(item.uri.toString())
        h.b.progress.isVisible = pos > 0 && item.durationMs > 0
        if (pos > 0 && item.durationMs > 0) h.b.progress.progress = (pos * 1000 / item.durationMs).toInt()
        val selected = selection.isSelected(item)
        h.b.check.isVisible = selected
        h.b.root.paintSelected(selected)
        h.b.root.setOnClickListener { onClick(item) }
        h.b.root.setOnLongClickListener { onLongClick(item); true }
    }
}

class ResumeAdapter(
    private val prefs: PlayerPrefs,
    private val onClick: (MediaItem) -> Unit,
) : ListAdapter<MediaItem, ResumeAdapter.VH>(MEDIA_DIFF) {

    class VH(val b: ItemResumeBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(ItemResumeBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(h: VH, position: Int) {
        val item = getItem(position)
        val pos = prefs.position(item.uri.toString())
        h.b.title.text = item.title
        h.b.left.text = "${Format.time((item.durationMs - pos).coerceAtLeast(0))} left"
        h.b.progress.progress = if (item.durationMs > 0) (pos * 1000 / item.durationMs).toInt() else 0
        Glide.with(h.b.thumb).load(item.uri).centerCrop().into(h.b.thumb)
        h.b.root.setOnClickListener { onClick(item) }
    }
}

// ------------------------------------------------------------------ music

class SongAdapter(
    private val scope: LifecycleCoroutineScope,
    private val selection: Selection,
    private val onClick: (MediaItem, Int) -> Unit,
    private val onMore: (MediaItem, View) -> Unit,
    private val onLongClick: (MediaItem) -> Unit,
) : ListAdapter<MediaItem, SongAdapter.VH>(MEDIA_DIFF) {

    /** The track currently playing, drawn in the accent colour. */
    var playingUri: android.net.Uri? = null
        set(v) {
            if (field == v) return
            val old = currentList.indexOfFirst { it.uri == field }
            field = v
            if (old >= 0) notifyItemChanged(old)
            val now = currentList.indexOfFirst { it.uri == v }
            if (now >= 0) notifyItemChanged(now)
        }

    class VH(val b: ItemSongBinding) : RecyclerView.ViewHolder(b.root) { var job: Job? = null }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(ItemSongBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(h: VH, position: Int) {
        val item = getItem(position)
        val ctx = h.b.root.context
        h.b.title.text = item.title
        h.b.title.setTextColor(if (item.uri == playingUri) com.powerplayer.app.ui.AppTheme.color(ctx, R.attr.ppPlaying) else ctx.getColor(R.color.text))
        h.b.badge.text = item.format.ifEmpty { "AUDIO" }
        h.b.meta.text = listOf(item.artist.ifEmpty { ctx.getString(R.string.unknown_artist) }, Format.time(item.durationMs))
            .joinToString(" · ")
        h.job?.cancel()
        h.b.art.setPadding(dp(ctx, 14))
        h.b.art.scaleType = ImageView.ScaleType.CENTER_INSIDE
        h.b.art.setImageResource(R.drawable.ic_music_note_art)
        h.job = scope.launch {
            ArtLoader.load(ctx, item, 160)?.let {
                h.b.art.setPadding(0)
                h.b.art.scaleType = ImageView.ScaleType.CENTER_CROP
                h.b.art.setImageBitmap(it)
            }
        }
        h.b.root.setOnClickListener {
            val p = h.bindingAdapterPosition
            if (p != RecyclerView.NO_POSITION) onClick(getItem(p), p)
        }
        h.b.btnMore.setOnClickListener { onMore(item, it) }
        val selected = selection.isSelected(item)
        h.b.btnMore.isVisible = !selection.active
        h.b.checkBox.isVisible = selection.active
        h.b.check.isVisible = selected
        h.b.checkEmpty.isVisible = !selected
        h.b.root.paintSelected(selected)
        h.b.root.setOnLongClickListener { onLongClick(item); true }
    }
}

data class MediaGroup(
    val name: String,
    val items: List<MediaItem>,
    val iconRes: Int,
    /** Playlist id; [NEW_PLAYLIST] for the "New playlist" row, [FAVOURITES] for favourites, 0 otherwise. */
    val id: Long = 0,
    /** Overrides the "N tracks · time" line. */
    val meta: String? = null,
) {
    companion object {
        const val NEW_PLAYLIST = -2L
        const val FAVOURITES = -1L
    }
}

class GroupAdapter(
    private val onClick: (MediaGroup) -> Unit,
    private val onLongClick: (MediaGroup) -> Unit = {},
) : ListAdapter<MediaGroup, GroupAdapter.VH>(object : DiffUtil.ItemCallback<MediaGroup>() {
        override fun areItemsTheSame(a: MediaGroup, b: MediaGroup) = a.id == b.id && a.name == b.name
        override fun areContentsTheSame(a: MediaGroup, b: MediaGroup) =
            a.items.size == b.items.size && a.meta == b.meta && a.name == b.name
    }) {

    class VH(val b: ItemGroupBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(ItemGroupBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(h: VH, position: Int) {
        val g = getItem(position)
        val ctx = h.b.root.context
        val accentSoft = com.powerplayer.app.ui.AppTheme.color(ctx, R.attr.ppAccentSoft)
        h.b.title.text = g.name
        h.b.meta.text = g.meta ?: run {
            val total = g.items.sumOf { it.durationMs }
            "${g.items.size} ${if (g.items.size == 1) "track" else "tracks"} · ${Format.time(total)}"
        }
        h.b.icon.setImageResource(g.iconRes)
        h.b.icon.imageTintList = android.content.res.ColorStateList.valueOf(accentSoft)
        h.b.title.setTextColor(if (g.id == MediaGroup.NEW_PLAYLIST) accentSoft else ctx.getColor(R.color.text))
        h.b.root.setOnClickListener { onClick(g) }
        h.b.root.setOnLongClickListener { onLongClick(g); true }
    }
}

private fun View.setPadding(px: Int) = setPadding(px, px, px, px)
private fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()
