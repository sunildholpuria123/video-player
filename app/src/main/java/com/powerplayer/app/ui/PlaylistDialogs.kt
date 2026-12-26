package com.powerplayer.app.ui

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.powerplayer.app.R
import com.powerplayer.app.data.MediaItem
import com.powerplayer.app.data.PlaylistStore

object PlaylistDialogs {

    /** A single-line name field in the app's dialog style. */
    fun promptName(context: Context, title: String, initial: String = "", button: String = "Save", onOk: (String) -> Unit) {
        val dp = context.resources.displayMetrics.density
        val input = EditText(context).apply {
            setText(initial)
            setSelection(initial.length)
            hint = "Playlist name"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_DONE
            maxLines = 1
            setBackgroundResource(R.drawable.bg_ground_r14)
            setTextColor(context.getColor(R.color.text))
            setHintTextColor(context.getColor(R.color.muted))
            setPadding((14 * dp).toInt(), 0, (14 * dp).toInt(), 0)
            minHeight = (48 * dp).toInt()
        }
        val frame = FrameLayout(context).apply {
            setPadding((24 * dp).toInt(), (8 * dp).toInt(), (24 * dp).toInt(), 0)
            addView(input)
        }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(title)
            .setView(frame)
            .setPositiveButton(button) { _, _ -> onOk(input.text.toString()) }
            .setNegativeButton(R.string.cancel, null)
            .show()
        input.requestFocus()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }

    /** "Add to playlist": pick an existing playlist or make a new one. */
    fun addToPlaylist(context: Context, items: List<MediaItem>) {
        if (items.isEmpty()) return
        val store = PlaylistStore.get(context)
        val lists = store.playlists.value
        val labels = listOf("+  New playlist") + lists.map { "${it.name}  ·  ${it.uris.size}" }
        val uris = items.map { it.uri.toString() }
        MaterialAlertDialogBuilder(context)
            .setTitle("Add to playlist")
            .setItems(labels.toTypedArray()) { _, i ->
                if (i == 0) {
                    promptName(context, "New playlist", button = "Create") { name ->
                        val p = store.create(name, uris)
                        toast(context, "Added to ${p.name}")
                    }
                } else {
                    val p = lists[i - 1]
                    val added = store.add(p.id, uris)
                    toast(context, if (added == 0) "Already in ${p.name}" else "Added to ${p.name}")
                }
            }
            .show()
    }

    fun confirmDelete(context: Context, name: String, onYes: () -> Unit) {
        MaterialAlertDialogBuilder(context)
            .setTitle("Delete \"$name\"?")
            .setMessage("The songs stay on your phone. Only the playlist is removed.")
            .setPositiveButton("Delete") { _, _ -> onYes() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun toast(context: Context, msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
}
