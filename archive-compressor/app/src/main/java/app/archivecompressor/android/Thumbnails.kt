package app.archivecompressor.android

import android.graphics.Bitmap
import android.util.LruCache
import app.archivecompressor.core.IndexedEntry
import app.archivecompressor.core.Workspace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Small decoded previews for the contents grid, and screen-sized images for the viewer. */
class Thumbnails {
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8 / 1024).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }
    private val permits = Semaphore(4)

    fun clear() = cache.evictAll()

    /** A preview at least [px] wide; tall images show their top part in a 3:4 crop. */
    suspend fun thumbnail(ws: Workspace, e: IndexedEntry, px: Int): Bitmap? =
        load(ws, e, "t${e.id}") { bytes ->
            val bottom = if (e.height > e.width * 2) minOf(e.height, e.width * 4 / 3) else e.height
            val targetH = (px.toLong() * bottom / maxOf(1, e.width)).toInt()
            RegionDecode.decode(bytes, e.width, 0, bottom, px, targetH)
        }

    /** An image for the full-screen viewer, at most about [maxPixels] pixels. */
    suspend fun full(ws: Workspace, e: IndexedEntry, screenWidth: Int, maxPixels: Long = 12_000_000): Bitmap? =
        load(ws, e, "f${e.id}") { bytes ->
            var targetW = minOf(e.width, screenWidth * 2)
            while (targetW > 64 && targetW.toLong() * targetW * e.height / maxOf(1, e.width) > maxPixels) targetW /= 2
            val targetH = (targetW.toLong() * e.height / maxOf(1, e.width)).toInt()
            RegionDecode.decode(bytes, e.width, 0, e.height, targetW, targetH)
        }

    private suspend fun load(ws: Workspace, e: IndexedEntry, key: String, decode: (ByteArray) -> Bitmap?): Bitmap? {
        cache.get(key)?.let { return it }
        if (!e.kind.isImage || e.width <= 0) return null
        return permits.withPermit {
            withContext(Dispatchers.IO) {
                cache.get(key) ?: try {
                    decode(ws.readBytes(e.id))?.also { cache.put(key, it) }
                } catch (t: Throwable) {
                    null
                }
            }
        }
    }
}
