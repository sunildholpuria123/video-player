package com.powerplayer.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Playlist(
    val id: Long,
    val name: String,
    /** Track URIs in play order. */
    val uris: List<String>,
    val createdAt: Long,
)

/**
 * User playlists, saved as JSON in the app's private storage.
 * Tracks are stored by URI so a playlist survives rescans; tracks that were deleted are skipped.
 */
class PlaylistStore private constructor(context: Context) {

    private val file = File(context.filesDir, "playlists.json")
    private val _playlists = MutableStateFlow(load())
    val playlists: StateFlow<List<Playlist>> = _playlists

    fun get(id: Long): Playlist? = _playlists.value.firstOrNull { it.id == id }

    fun create(name: String, uris: List<String> = emptyList()): Playlist {
        val p = Playlist(System.currentTimeMillis(), name.trim().ifEmpty { "New playlist" }, uris.distinct(), System.currentTimeMillis())
        save(_playlists.value + p)
        return p
    }

    fun rename(id: Long, name: String) = update(id) { it.copy(name = name.trim().ifEmpty { it.name }) }

    fun delete(id: Long) = save(_playlists.value.filterNot { it.id == id })

    /** Adds tracks to the end, skipping ones already in the playlist. Returns how many were added. */
    fun add(id: Long, uris: List<String>): Int {
        var added = 0
        update(id) { p ->
            val fresh = uris.distinct().filterNot { it in p.uris }
            added = fresh.size
            p.copy(uris = p.uris + fresh)
        }
        return added
    }

    /** Removes deleted files from every playlist. */
    fun removeEverywhere(uris: Collection<String>) {
        val set = uris.toSet()
        if (_playlists.value.none { p -> p.uris.any { it in set } }) return
        save(_playlists.value.map { p -> p.copy(uris = p.uris.filterNot { it in set }) })
    }

    fun remove(id: Long, uri: String) = update(id) { it.copy(uris = it.uris - uri) }

    fun move(id: Long, from: Int, to: Int) = update(id) { p ->
        if (from !in p.uris.indices || to !in p.uris.indices) return@update p
        val list = p.uris.toMutableList()
        list.add(to, list.removeAt(from))
        p.copy(uris = list)
    }

    private fun update(id: Long, change: (Playlist) -> Playlist) =
        save(_playlists.value.map { if (it.id == id) change(it) else it })

    private fun save(list: List<Playlist>) {
        _playlists.value = list
        val json = JSONArray()
        list.forEach { p ->
            json.put(JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("created", p.createdAt)
                put("uris", JSONArray(p.uris))
            })
        }
        runCatching {
            val tmp = File(file.parentFile, "playlists.json.tmp")
            tmp.writeText(json.toString())
            tmp.renameTo(file)
        }
    }

    private fun load(): List<Playlist> = runCatching {
        if (!file.exists()) return emptyList()
        val json = JSONArray(file.readText())
        (0 until json.length()).map { i ->
            val o = json.getJSONObject(i)
            val uris = o.getJSONArray("uris")
            Playlist(
                id = o.getLong("id"),
                name = o.getString("name"),
                uris = (0 until uris.length()).map { uris.getString(it) },
                createdAt = o.optLong("created"),
            )
        }
    }.getOrDefault(emptyList())

    companion object {
        @Volatile
        private var instance: PlaylistStore? = null

        fun get(context: Context): PlaylistStore = instance ?: synchronized(this) {
            instance ?: PlaylistStore(context.applicationContext).also { instance = it }
        }
    }
}
