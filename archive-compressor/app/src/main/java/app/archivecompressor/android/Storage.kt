package app.archivecompressor.android

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileNotFoundException

object Storage {
    const val OUTPUT_FOLDER = "Compressed"

    fun displayName(ctx: Context, uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        return try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (e: Exception) {
            null
        } ?: uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun size(ctx: Context, uri: Uri): Long? = try {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
    } catch (e: Exception) {
        null
    }

    /** Copies [uri] to [dest], reporting progress as a fraction when the size is known. */
    fun copy(ctx: Context, uri: Uri, dest: File, onProgress: (Float?) -> Unit) {
        val total = size(ctx, uri)?.takeIf { it > 0 }
        val input = ctx.contentResolver.openInputStream(uri) ?: throw FileNotFoundException("Can't open $uri")
        input.use { src ->
            dest.outputStream().use { out ->
                val buf = ByteArray(256 * 1024)
                var copied = 0L
                var lastReport = 0L
                while (true) {
                    val r = src.read(buf)
                    if (r < 0) break
                    out.write(buf, 0, r)
                    copied += r
                    if (copied - lastReport > 4 * 1024 * 1024) {
                        lastReport = copied
                        onProgress(total?.let { (copied.toDouble() / it).toFloat().coerceIn(0f, 1f) })
                    }
                }
            }
        }
    }

    /** Output file name for an input name: "Vol 1.cbr" -> "Vol 1.compressed.cbz". */
    fun outputName(inputName: String): String {
        val dot = inputName.lastIndexOf('.')
        val base = if (dot > 0) inputName.substring(0, dot) else inputName
        val ext = if (dot > 0) inputName.substring(dot + 1).lowercase() else ""
        val outExt = if (ext.startsWith("cb")) "cbz" else "zip"
        return "$base.compressed.$outExt"
    }

    fun shareMime(name: String) = if (name.endsWith(".cbz")) "application/vnd.comicbook+zip" else "application/zip"

    class Saved(val uri: Uri, val location: String)

    /** Saves [src] to Downloads/Compressed. Falls back to app storage on Android 8–9 without storage permission. */
    fun saveOutput(ctx: Context, src: File, name: String): Saved {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                // octet-stream stops MediaStore from appending ".zip" to ".cbz" names.
                put(MediaStore.Downloads.MIME_TYPE, if (name.endsWith(".zip")) "application/zip" else "application/octet-stream")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$OUTPUT_FOLDER")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = ctx.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw FileNotFoundException("Couldn't create the output file in Downloads.")
            try {
                resolver.openOutputStream(uri)!!.use { out -> src.inputStream().use { it.copyTo(out, 256 * 1024) } }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            val finalName = displayName(ctx, uri) ?: name
            return Saved(uri, "Downloads/$OUTPUT_FOLDER/$finalName")
        }
        val granted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        @Suppress("DEPRECATION")
        val dir = if (granted) File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), OUTPUT_FOLDER)
        else File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, OUTPUT_FOLDER)
        dir.mkdirs()
        var dest = File(dir, name)
        var n = 2
        while (dest.exists()) dest = File(dir, name.replaceFirst(".compressed.", ".compressed ($n).").also { n++ })
        src.copyTo(dest)
        // The file is saved at this point; a missing share link must not fail the job.
        val uri = try {
            FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", dest)
        } catch (e: IllegalArgumentException) {
            Uri.fromFile(dest)
        }
        return Saved(uri, if (granted) "Downloads/$OUTPUT_FOLDER/${dest.name}" else dest.absolutePath)
    }
}
