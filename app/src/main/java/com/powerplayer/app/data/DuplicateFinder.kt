package com.powerplayer.app.data

/**
 * Finds files that are copies of each other by title.
 *
 * Two files match when their titles are the same after ignoring letter case, the file extension,
 * separators (_ . - and spaces) and the markers phones and PCs add to copies:
 * "Song (1)", "Song [2]", "Song - Copy", "Song copy 3", "Copy of Song".
 * Videos are only compared with videos and music with music (the same title in a different
 * format, e.g. song.mp3 and song.flac, counts as a duplicate).
 */
object DuplicateFinder {

    data class Group(val label: String, val items: List<MediaItem>) {
        /** Space freed by deleting every copy except the first (the one we suggest keeping). */
        val reclaimableBytes: Long get() = items.drop(1).sumOf { it.sizeBytes }
    }

    private val copySuffixes = listOf(
        Regex("""\s*[(\[]\s*\d{1,3}\s*[)\]]$"""),                 // "name (1)", "name [2]"
        Regex("""\s*[-_]?\s*copy(\s*[(\[]?\d{1,3}[)\]]?)?$"""),   // "name - Copy", "name copy 2", "name_copy(3)"
    )
    private val copyPrefix = Regex("""^copy\s+of\s+""")
    private val separators = Regex("""[^\p{L}\p{N}]+""")

    fun normalize(item: MediaItem): String {
        var name = item.title.trim()
        // Video titles are file names; drop a trailing extension like ".mkv".
        val ext = name.substringAfterLast('.', "")
        if (ext.isNotEmpty() && ext.length <= 5 && ext.all { it.isLetterOrDigit() } && name.length > ext.length + 1) {
            name = name.dropLast(ext.length + 1)
        }
        name = name.lowercase()
        name = name.replace(copyPrefix, "")
        var changed = true
        while (changed) {
            changed = false
            for (r in copySuffixes) {
                val next = name.replace(r, "")
                if (next != name && next.isNotBlank()) { name = next; changed = true }
            }
        }
        return name.replace(separators, " ").trim()
    }

    /** Groups with 2+ files, biggest space savings first. The first file of each group is the one to keep. */
    fun find(items: List<MediaItem>): List<Group> =
        items.groupBy { (if (it.isVideo) "v:" else "a:") + normalize(it) }
            .filterKeys { it.length > 2 }
            .values
            .filter { it.size > 1 }
            .map { copies ->
                // Keep the best copy: highest resolution, then biggest file, then the oldest one.
                val sorted = copies.sortedWith(
                    compareByDescending<MediaItem> { it.width.toLong() * it.height }
                        .thenByDescending { it.sizeBytes }
                        .thenBy { it.dateAdded }
                )
                val best = sorted.first()
                Group(if (best.isVideo) best.title.substringBeforeLast('.', best.title) else best.title, sorted)
            }
            .sortedByDescending { it.reclaimableBytes }
}
