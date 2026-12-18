package app.archivecompressor.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import app.archivecompressor.core.BoundsReader
import app.archivecompressor.core.CompressionSettings
import app.archivecompressor.core.Encoded
import app.archivecompressor.core.OutputFormat
import app.archivecompressor.core.Piece
import app.archivecompressor.core.Rendered
import app.archivecompressor.core.Sizing
import app.archivecompressor.core.Slice
import app.archivecompressor.core.StripRenderer
import java.io.ByteArrayOutputStream
import java.io.InputStream

object AndroidBounds : BoundsReader {
    override fun read(input: InputStream): Pair<Int, Int>? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeStream(input, null, o)
        return if (o.outWidth > 0 && o.outHeight > 0) o.outWidth to o.outHeight else null
    }
}

/** Decodes only the rows of an image that are needed, falling back to a full decode for formats without region support. */
object RegionDecode {
    fun newDecoder(bytes: ByteArray): BitmapRegionDecoder? = try {
        if (Build.VERSION.SDK_INT >= 31) BitmapRegionDecoder.newInstance(bytes, 0, bytes.size)
        else @Suppress("DEPRECATION") BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false)
    } catch (e: Exception) {
        null
    }

    /** Rows [top, bottom) of the image, subsampled so the result is at least [targetW] x [targetH]. */
    fun decode(bytes: ByteArray, width: Int, top: Int, bottom: Int, targetW: Int, targetH: Int): Bitmap? {
        val sample = Sizing.sampleSize(width, bottom - top, maxOf(1, targetW), maxOf(1, targetH))
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        newDecoder(bytes)?.let { dec ->
            try {
                dec.decodeRegion(Rect(0, top, minOf(width, dec.width), minOf(bottom, dec.height)), opts)?.let { return it }
            } catch (e: Exception) {
                // fall through to a full decode
            } finally {
                dec.recycle()
            }
        }
        val full = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        val t = top / sample
        val b = minOf(full.height, maxOf(t + 1, bottom / sample))
        if (t == 0 && b == full.height) return full
        val cropped = Bitmap.createBitmap(full, 0, t, full.width, b - t)
        if (cropped !== full) full.recycle()
        return cropped
    }
}

class AndroidStripRenderer : StripRenderer {
    override fun render(piece: Piece, open: (Int) -> InputStream, gapColor: Int, settings: CompressionSettings): Rendered? {
        val canvasBitmap = try {
            Bitmap.createBitmap(piece.width, piece.height, Bitmap.Config.ARGB_8888)
        } catch (e: OutOfMemoryError) {
            return null
        }
        try {
            val canvas = Canvas(canvasBitmap)
            canvas.drawColor(gapColor)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
            val failed = HashSet<Int>()
            var cachedId = -1
            var cachedBytes: ByteArray? = null
            var y = 0
            piece.slices.forEachIndexed { i, slice ->
                if (i > 0) y += piece.gap
                if (slice.item.id != cachedId) {
                    cachedId = slice.item.id
                    cachedBytes = runCatching { open(slice.item.id).use { it.readBytes() } }.getOrNull()
                }
                if (!draw(canvas, paint, cachedBytes, slice, y, piece.width)) failed += slice.item.id
                y += slice.dstHeight
            }
            val format = if (settings.format == OutputFormat.WEBP && piece.height > 16383) OutputFormat.JPEG else settings.format
            val cf = when (format) {
                OutputFormat.JPEG -> Bitmap.CompressFormat.JPEG
                OutputFormat.WEBP -> if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
            }
            val out = ByteArrayOutputStream(1 shl 20)
            if (!canvasBitmap.compress(cf, settings.quality, out)) return null
            return Rendered(Encoded(out.toByteArray(), format), failed.size)
        } finally {
            canvasBitmap.recycle()
        }
    }

    private fun draw(canvas: Canvas, paint: Paint, bytes: ByteArray?, slice: Slice, y: Int, width: Int): Boolean {
        if (bytes == null) return false
        val bmp = try {
            RegionDecode.decode(bytes, slice.item.width, slice.srcTop, slice.srcBottom, width, slice.dstHeight)
        } catch (e: OutOfMemoryError) {
            null
        } ?: return false
        canvas.drawBitmap(bmp, null, Rect(0, y, width, y + slice.dstHeight), paint)
        bmp.recycle()
        return true
    }
}
