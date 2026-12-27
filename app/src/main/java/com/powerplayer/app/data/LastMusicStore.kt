package com.powerplayer.app.data

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** The music queue as it was when the app was last used. */
data class LastMusic(
    val queue: List<MediaItem>,
    /** Play order: indices into [queue] (shuffled when shuffle was on). */
    val order: List<Int>,
    val orderPos: Int,
    val positionMs: Long,
)

/**
 * Remembers the last music queue, song and position so listening continues after the app was
 * closed. The queue (big, changes rarely) is a JSON file written in the background; the song
 * index and position (small, change all the time) are preferences.
 */
class LastMusicStore(context: Context) {

    private val file = File(context.filesDir, "last_music.json")
    private val prefs = context.getSharedPreferences("last_music", Context.MODE_PRIVATE)

    /** Cheap check, safe on the main thread. */
    val exists: Boolean get() = prefs.contains(KEY_INDEX)

    fun saveQueue(queue: List<MediaItem>, order: List<Int>) {
        writer.execute {
            runCatching {
                val items = JSONArray()
                queue.forEach { items.put(toJson(it)) }
                val json = JSONObject().put("items", items).put("order", JSONArray(order))
                val tmp = File(file.parentFile, "last_music.json.tmp")
                tmp.writeText(json.toString())
                tmp.renameTo(file)
            }
        }
    }

    fun savePlace(orderPos: Int, positionMs: Long) {
        prefs.edit().putInt(KEY_INDEX, orderPos).putLong(KEY_POSITION, positionMs.coerceAtLeast(0)).apply()
    }

    fun clear() {
        prefs.edit().clear().apply()
        writer.execute { file.delete() }
    }

    /** Reads the file: call off the main thread. Null when there is nothing usable. */
    fun load(): LastMusic? = runCatching {
        if (!exists || !file.exists()) return null
        val json = JSONObject(file.readText())
        val items = json.getJSONArray("items")
        val queue = (0 until items.length()).map { fromJson(items.getJSONObject(it)) }
        if (queue.isEmpty()) return null
        val saved = json.getJSONArray("order")
        val order = (0 until saved.length()).map { saved.getInt(it) }
            .takeIf { it.sorted() == queue.indices.toList() } ?: queue.indices.toList()
        LastMusic(queue, order, prefs.getInt(KEY_INDEX, 0).coerceIn(order.indices), prefs.getLong(KEY_POSITION, 0))
    }.getOrNull()

    private fun toJson(m: MediaItem) = JSONObject()
        .put("id", m.id).put("uri", m.uri.toString()).put("title", m.title).put("artist", m.subtitle)
        .put("duration", m.durationMs).put("size", m.sizeBytes).put("folder", m.folder)
        .put("added", m.dateAdded).put("albumId", m.albumId).put("album", m.album).put("format", m.format)

    private fun fromJson(o: JSONObject) = MediaItem(
        id = o.getLong("id"),
        uri = Uri.parse(o.getString("uri")),
        title = o.getString("title"),
        subtitle = o.optString("artist"),
        durationMs = o.optLong("duration"),
        sizeBytes = o.optLong("size"),
        folder = o.optString("folder"),
        dateAdded = o.optLong("added"),
        albumId = o.optLong("albumId", -1),
        isVideo = false,
        format = o.optString("format"),
        album = o.optString("album"),
    )

    private companion object {
        const val KEY_INDEX = "index"
        const val KEY_POSITION = "position"
        /** One thread, so a newer queue is never overwritten by an older one. */
        val writer = Executors.newSingleThreadExecutor()
    }
}
