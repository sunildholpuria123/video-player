package com.powerplayer.app.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Size
import com.powerplayer.app.data.MediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Loads embedded album art / thumbnails for audio files. */
object ArtLoader {
    suspend fun load(context: Context, item: MediaItem, size: Int = 512): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            if (Build.VERSION.SDK_INT >= 29 && item.uri.scheme == "content") {
                context.contentResolver.loadThumbnail(item.uri, Size(size, size), null)
            } else {
                item.albumArtUri?.let { uri ->
                    context.contentResolver.openInputStream(uri)?.use(BitmapFactory::decodeStream)
                }
            }
        }.getOrNull()
    }
}
