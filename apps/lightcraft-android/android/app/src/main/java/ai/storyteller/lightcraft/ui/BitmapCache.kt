package ai.storyteller.lightcraft.ui

import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap

/** Rendered images by key, at most [bytes] of them (grid thumbnails, preset and profile looks). */
class BitmapCache(bytes: Int) {
    private val cache = object : LruCache<String, ImageBitmap>(bytes) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    fun peek(key: String): ImageBitmap? = cache.get(key)

    suspend fun load(key: String, render: suspend () -> ImageBitmap?): ImageBitmap? = peek(key) ?: render()?.also { cache.put(key, it) }

    fun clear() = cache.evictAll()
}
