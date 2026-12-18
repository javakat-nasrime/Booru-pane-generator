package app.archivecompressor.core

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipFile
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream

/** One file of the archive, after path clean-up. [id] stays stable between the app and the background job. */
data class IndexedEntry(
    val id: Int,
    val path: String,
    val size: Long,
    val kind: ImageKind,
    val width: Int,
    val height: Int,
) {
    val folder get() = path.substringBeforeLast('/', "")
    val fileName get() = path.substringAfterLast('/')
}

/** Reads an image's pixel size from its header. Null when it isn't a decodable image. */
fun interface BoundsReader {
    fun read(input: InputStream): Pair<Int, Int>?
}

fun interface EntryAccess {
    fun open(id: Int): InputStream
}

/**
 * Random access to the files of an archive. ZIP files are read in place; 7z and RAR are unpacked to
 * [extractDir] once, because reading a file in the middle of them means decompressing everything before it.
 */
class Workspace private constructor(
    val type: ArchiveType,
    val entries: List<IndexedEntry>,
    val junkCount: Int,
    private val zip: ZipFile?,
    private val zipEntries: List<ZipArchiveEntry>,
    private val extractDir: File,
) : EntryAccess, Closeable {

    override fun open(id: Int): InputStream =
        if (zip != null) zip.getInputStream(zipEntries[id]) else File(extractDir, id.toString()).inputStream()

    fun readBytes(id: Int): ByteArray = open(id).use { it.readBytes() }

    override fun close() {
        zip?.close()
    }

    companion object {
        private const val PASSWORD_MESSAGE = "Password-protected archives aren't supported."

        /** Lists (and for 7z/RAR unpacks) the archive, sniffing each file's type and pixel size. */
        suspend fun build(
            file: File,
            type: ArchiveType,
            extractDir: File,
            bounds: BoundsReader,
            onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        ): Workspace {
            if (type == ArchiveType.ZIP) {
                val zip = ZipFile.builder().setFile(file).get()
                try {
                    val files = zip.entries.toList().filter { !it.isDirectory }
                    val entries = ArrayList<IndexedEntry>()
                    var junk = 0
                    files.forEachIndexed { id, e ->
                        val path = NameUtils.sanitize(e.name)
                        if (path == null || NameUtils.isJunk(path)) {
                            if (path != null) junk++
                        } else {
                            if (!zip.canReadEntryData(e)) {
                                if (e.generalPurposeBit.usesEncryption()) throw UnsupportedArchiveException(PASSWORD_MESSAGE)
                                throw UnsupportedArchiveException("“${e.name}” uses an unsupported ZIP compression method.")
                            }
                            entries += zip.getInputStream(e).use { describe(id, path, maxOf(0L, e.size), it, bounds) }
                        }
                        onProgress(id + 1, files.size)
                    }
                    return Workspace(type, entries, junk, zip, files, extractDir)
                } catch (t: Throwable) {
                    zip.close()
                    throw t
                }
            }

            extractDir.deleteRecursively()
            extractDir.mkdirs()
            return Archives.open(file, type, File(extractDir, ".tmp")).use { src ->
                val listed = src.list().filter { !it.isDirectory }
                val needed = listed.sumOf { it.size }
                val free = extractDir.usableSpace
                if (free in 1 until needed + (64L shl 20)) {
                    throw IOException("Unpacking needs ${formatBytes(needed)} of free space; ${formatBytes(free)} is available.")
                }
                val entries = ArrayList<IndexedEntry>()
                var junk = 0
                var id = 0
                src.forEach { info, stream ->
                    val myId = id++
                    val path = NameUtils.sanitize(info.name)
                    if (path == null || NameUtils.isJunk(path)) {
                        if (path != null) junk++
                    } else {
                        val dest = File(extractDir, myId.toString())
                        dest.outputStream().use { stream.copyTo(it, 64 * 1024) }
                        entries += dest.inputStream().use { describe(myId, path, dest.length(), it, bounds) }
                    }
                    onProgress(myId + 1, listed.size)
                    true
                }
                File(extractDir, ".tmp").deleteRecursively()
                Workspace(type, entries, junk, null, emptyList(), extractDir)
            }
        }

        /** Reopens a workspace from a saved plan in the background job, without listing or unpacking again. */
        fun reopen(file: File, type: ArchiveType, extractDir: File): Workspace {
            if (type == ArchiveType.ZIP) {
                val zip = ZipFile.builder().setFile(file).get()
                return Workspace(type, emptyList(), 0, zip, zip.entries.toList().filter { !it.isDirectory }, extractDir)
            }
            return Workspace(type, emptyList(), 0, null, emptyList(), extractDir)
        }

        private fun describe(id: Int, path: String, size: Long, input: InputStream, bounds: BoundsReader): IndexedEntry {
            val s = BufferedInputStream(input, 64 * 1024)
            s.mark(ImageSniffer.HEADER_BYTES)
            val header = ByteArray(ImageSniffer.HEADER_BYTES)
            val n = Archives.readUpTo(s, header)
            s.reset()
            val kind = ImageSniffer.sniff(header, n)
            val dims = if (kind.isImage) runCatching { bounds.read(s) }.getOrNull() else null
            return IndexedEntry(id, path, size, kind, dims?.first ?: 0, dims?.second ?: 0)
        }
    }
}
