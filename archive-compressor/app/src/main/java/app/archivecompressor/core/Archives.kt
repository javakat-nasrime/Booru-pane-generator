package app.archivecompressor.core

import com.github.junrar.Archive
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.zip.ZipFile
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream

enum class ArchiveType(val label: String) { ZIP("ZIP"), SEVEN_Z("7z"), RAR("RAR") }

class UnsupportedArchiveException(message: String) : IOException(message)

data class EntryInfo(val name: String, val size: Long, val isDirectory: Boolean)

interface ArchiveSource : Closeable {
    /** All entries in the order [forEach] visits them. */
    fun list(): List<EntryInfo>

    /**
     * Visits every non-directory entry in archive order. The stream is only valid inside the callback.
     * Return false from [block] to stop early.
     */
    suspend fun forEach(block: suspend (EntryInfo, InputStream) -> Boolean)
}

object Archives {
    fun detect(file: File): ArchiveType {
        val h = ByteArray(8)
        val n = file.inputStream().use { readUpTo(it, h) }
        fun at(i: Int) = if (i < n) h[i].toInt() and 0xFF else -1
        return when {
            at(0) == 0x50 && at(1) == 0x4B && (at(2) == 3 || at(2) == 5 || at(2) == 7) -> ArchiveType.ZIP
            at(0) == 0x37 && at(1) == 0x7A && at(2) == 0xBC && at(3) == 0xAF && at(4) == 0x27 && at(5) == 0x1C -> ArchiveType.SEVEN_Z
            at(0) == 0x52 && at(1) == 0x61 && at(2) == 0x72 && at(3) == 0x21 && at(4) == 0x1A && at(5) == 0x07 ->
                if (at(6) == 0x00) ArchiveType.RAR
                else throw UnsupportedArchiveException("RAR5 archives aren't supported. Re-pack it as ZIP or 7z.")
            else -> throw UnsupportedArchiveException("This isn't a ZIP, CBZ, 7z or RAR archive.")
        }
    }

    fun open(file: File, type: ArchiveType, tempDir: File): ArchiveSource = when (type) {
        ArchiveType.ZIP -> ZipSource(file)
        ArchiveType.SEVEN_Z -> SevenZSource(file)
        ArchiveType.RAR -> RarSource(file, tempDir)
    }

    fun readUpTo(input: InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val r = input.read(buf, total, buf.size - total)
            if (r < 0) break
            total += r
        }
        return total
    }
}

private const val PASSWORD_MESSAGE = "Password-protected archives aren't supported."

private class ZipSource(file: File) : ArchiveSource {
    private val zip = ZipFile.builder().setFile(file).get()
    private val entries = zip.entries.toList()

    override fun list() = entries.map { EntryInfo(it.name, maxOf(0L, it.size), it.isDirectory) }

    override suspend fun forEach(block: suspend (EntryInfo, InputStream) -> Boolean) {
        for (e in entries) {
            if (e.isDirectory) continue
            if (!zip.canReadEntryData(e)) {
                if (e.generalPurposeBit.usesEncryption()) throw UnsupportedArchiveException(PASSWORD_MESSAGE)
                throw UnsupportedArchiveException("“${e.name}” uses an unsupported ZIP compression method.")
            }
            val keepGoing = zip.getInputStream(e).use { block(EntryInfo(e.name, maxOf(0L, e.size), false), it) }
            if (!keepGoing) return
        }
    }

    override fun close() = zip.close()
}

private class SevenZSource(file: File) : ArchiveSource {
    private val sz = try {
        SevenZFile.builder().setFile(file).get()
    } catch (e: org.apache.commons.compress.PasswordRequiredException) {
        throw UnsupportedArchiveException(PASSWORD_MESSAGE)
    }

    override fun list() = sz.entries.map { EntryInfo(it.name, it.size, it.isDirectory) }

    override suspend fun forEach(block: suspend (EntryInfo, InputStream) -> Boolean) {
        val stream = object : InputStream() {
            override fun read(): Int = sz.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int = sz.read(b, off, len)
        }
        try {
            while (true) {
                val e = sz.nextEntry ?: break
                if (e.isDirectory) continue
                val info = EntryInfo(e.name, e.size, false)
                val keepGoing = if (e.hasStream()) block(info, stream) else block(info, ByteArrayInputStream(ByteArray(0)))
                if (!keepGoing) return
            }
        } catch (e: org.apache.commons.compress.PasswordRequiredException) {
            throw UnsupportedArchiveException(PASSWORD_MESSAGE)
        }
    }

    override fun close() = sz.close()
}

private class RarSource(file: File, private val tempDir: File) : ArchiveSource {
    private val rar = Archive(file)
    private val headers = rar.fileHeaders

    init {
        if (rar.isEncrypted) throw UnsupportedArchiveException(PASSWORD_MESSAGE)
    }

    override fun list() = headers.map { EntryInfo(it.fileName, it.fullUnpackSize, it.isDirectory) }

    override suspend fun forEach(block: suspend (EntryInfo, InputStream) -> Boolean) {
        tempDir.mkdirs()
        for (h in headers) {
            if (h.isDirectory) continue
            if (h.isEncrypted) throw UnsupportedArchiveException(PASSWORD_MESSAGE)
            val tmp = File.createTempFile("rar", null, tempDir)
            try {
                tmp.outputStream().use { rar.extractFile(h, it) }
                val keepGoing = tmp.inputStream().use { block(EntryInfo(h.fileName, h.fullUnpackSize, false), it) }
                if (!keepGoing) return
            } finally {
                tmp.delete()
            }
        }
    }

    override fun close() = rar.close()
}
