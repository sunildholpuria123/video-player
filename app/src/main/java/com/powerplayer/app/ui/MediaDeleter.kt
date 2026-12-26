package com.powerplayer.app.ui

import android.Manifest
import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.powerplayer.app.R
import com.powerplayer.app.data.MediaItem
import com.powerplayer.app.data.PlayerPrefs
import com.powerplayer.app.data.PlaylistStore
import com.powerplayer.app.player.AudioPlaybackService

/**
 * Permanently deletes media files, the way each Android version requires:
 * - Android 11+: the system "Allow … to delete?" dialog (it is the confirmation).
 * - Android 10: our confirmation, then the system prompt for files other apps created.
 * - Android 7–9: our confirmation plus the storage write permission.
 * Afterwards the files are forgotten everywhere in the app (playlists, favourites, resume
 * positions, the music queue) and [onDeleted] runs so the screen can refresh.
 *
 * Create it as a property of the activity (it registers result launchers).
 */
class MediaDeleter(
    private val activity: ComponentActivity,
    private val onDeleted: (Set<String>) -> Unit,
) {
    private var pending: List<MediaItem> = emptyList()
    private var done: ((Boolean) -> Unit)? = null

    private val systemPrompt =
        activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                // Android 11+: already deleted by the system. Android 10: access granted, so retry.
                if (Build.VERSION.SDK_INT >= 30) finish(pending) else deleteDirectly(pending)
            } else finish(emptyList())
        }

    private val writePermission =
        activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) deleteDirectly(pending)
            else {
                Toast.makeText(activity, "Storage permission is needed to delete files", Toast.LENGTH_LONG).show()
                finish(emptyList())
            }
        }

    /** [onDone] gets true if anything was deleted. */
    fun delete(items: List<MediaItem>, onDone: (Boolean) -> Unit = {}) {
        if (items.isEmpty()) return
        pending = items
        done = onDone
        if (Build.VERSION.SDK_INT >= 30) {
            val request = MediaStore.createDeleteRequest(activity.contentResolver, items.map { it.uri })
            systemPrompt.launch(IntentSenderRequest.Builder(request.intentSender).build())
            return
        }
        val what = if (items.size == 1) "\"${items[0].title}\"" else "${items.size} files"
        MaterialAlertDialogBuilder(activity)
            .setTitle("Delete $what?")
            .setMessage("This permanently removes ${if (items.size == 1) "it" else "them"} from your phone.")
            .setPositiveButton("Delete") { _, _ ->
                if (Build.VERSION.SDK_INT < 29 && ContextCompat.checkSelfPermission(
                        activity, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
                ) writePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                else deleteDirectly(items)
            }
            .setNegativeButton(R.string.cancel) { _, _ -> finish(emptyList()) }
            .setOnCancelListener { finish(emptyList()) }
            .show()
    }

    private fun deleteDirectly(items: List<MediaItem>) {
        val deleted = mutableListOf<MediaItem>()
        for (item in items) {
            try {
                if (activity.contentResolver.delete(item.uri, null, null) > 0) deleted += item
            } catch (e: SecurityException) {
                // Android 10: files made by other apps need the user's OK first.
                if (Build.VERSION.SDK_INT == 29 && e is RecoverableSecurityException) {
                    pending = items - deleted.toSet()
                    if (deleted.isNotEmpty()) cleanUp(deleted)
                    systemPrompt.launch(IntentSenderRequest.Builder(e.userAction.actionIntent.intentSender).build())
                    return
                }
            }
        }
        finish(deleted)
    }

    private fun finish(deleted: List<MediaItem>) {
        if (deleted.isNotEmpty()) {
            cleanUp(deleted)
            Toast.makeText(
                activity, if (deleted.size == 1) "Deleted" else "Deleted ${deleted.size} files", Toast.LENGTH_SHORT
            ).show()
        }
        done?.invoke(deleted.isNotEmpty())
        done = null
        pending = emptyList()
    }

    private fun cleanUp(deleted: List<MediaItem>) {
        val keys = deleted.map { it.uri.toString() }.toSet()
        val prefs = PlayerPrefs(activity)
        keys.forEach(prefs::forget)
        PlaylistStore.get(activity).removeEverywhere(keys)
        AudioPlaybackService.onMediaDeleted(keys)
        onDeleted(keys)
    }
}
