package app.archivecompressor.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import app.archivecompressor.core.CompressionSettings
import app.archivecompressor.core.Encoded
import app.archivecompressor.core.ImageCodec
import app.archivecompressor.core.ImageKind
import app.archivecompressor.core.OutputFormat
import app.archivecompressor.core.Sizing
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class AndroidImageCodec : ImageCodec {
    override fun transcode(bytes: ByteArray, kind: ImageKind, settings: CompressionSettings): Encoded? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null

        val (tw, th) = Sizing.targetSize(w, h, settings.maxShortEdge)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = Sizing.sampleSize(w, h, tw, th)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        try {
            if (bmp.width != tw || bmp.height != th) bmp = replace(bmp, Bitmap.createScaledBitmap(bmp, tw, th, true))
            val orientation = if (kind == ImageKind.JPEG || kind == ImageKind.HEIF || kind == ImageKind.WEBP) exifOrientation(bytes) else ExifInterface.ORIENTATION_NORMAL
            bmp = replace(bmp, rotate(bmp, orientation))

            val longEdge = maxOf(bmp.width, bmp.height)
            // WebP is limited to 16383 px per side; tall strips fall back to JPEG (limit 65535).
            val format = if (settings.format == OutputFormat.WEBP && longEdge > 16383) OutputFormat.JPEG else settings.format
            if (format == OutputFormat.JPEG && longEdge > 65500) return null
            if (format == OutputFormat.JPEG && bmp.hasAlpha() && hasTransparency(bmp)) bmp = replace(bmp, flatten(bmp))

            val out = ByteArrayOutputStream(maxOf(1024, bytes.size / 3))
            val cf = when (format) {
                OutputFormat.JPEG -> Bitmap.CompressFormat.JPEG
                OutputFormat.WEBP -> if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
            }
            if (!bmp.compress(cf, settings.quality, out)) return null
            return Encoded(out.toByteArray(), format)
        } finally {
            bmp.recycle()
        }
    }

    private fun replace(old: Bitmap, new: Bitmap): Bitmap {
        if (new !== old) old.recycle()
        return new
    }

    private fun exifOrientation(bytes: ByteArray): Int = try {
        ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } catch (e: Exception) {
        ExifInterface.ORIENTATION_NORMAL
    }

    private fun rotate(bmp: Bitmap, orientation: Int): Bitmap {
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.setRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> m.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.setRotate(-90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> m.setRotate(-90f)
            else -> return bmp
        }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }

    private fun hasTransparency(bmp: Bitmap): Boolean {
        val row = IntArray(bmp.width)
        for (y in 0 until bmp.height) {
            bmp.getPixels(row, 0, bmp.width, 0, y, bmp.width, 1)
            for (p in row) if (p ushr 24 != 0xFF) return true
        }
        return false
    }

    private fun flatten(bmp: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
        Canvas(out).apply {
            drawColor(Color.WHITE)
            drawBitmap(bmp, 0f, 0f, null)
        }
        return out
    }
}
