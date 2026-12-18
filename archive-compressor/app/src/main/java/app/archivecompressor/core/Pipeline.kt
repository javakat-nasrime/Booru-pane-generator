package app.archivecompressor.core

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.io.File
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class Encoded(val bytes: ByteArray, val format: OutputFormat)

/** Decodes and re-encodes one image. Returns null when the image can't be decoded or encoded. */
fun interface ImageCodec {
    fun transcode(bytes: ByteArray, kind: ImageKind, settings: CompressionSettings): Encoded?
}

enum class Outcome { CONVERTED, KEPT_NOT_SMALLER, COPIED_ANIMATED, COPIED_OTHER, FAILED }

data class Progress(val done: Int, val total: Int, val bytesIn: Long, val bytesOut: Long, val current: String)

data class Report(
    val converted: Int = 0,
    val keptNotSmaller: Int = 0,
    val copiedAnimated: Int = 0,
    val copiedOther: Int = 0,
    val failed: Int = 0,
    val junkRemoved: Int = 0,
    val bytesIn: Long = 0,
    val bytesOut: Long = 0,
)

/** Result of compressing one image: the bytes to store, and whether they are the re-encoded ones. */
class ImageResult(val bytes: ByteArray, val format: OutputFormat?, val outcome: Outcome)

object ImageStep {
    fun apply(codec: ImageCodec, bytes: ByteArray, kind: ImageKind, settings: CompressionSettings): ImageResult {
        if (!kind.convertible || (kind == ImageKind.PNG && ImageSniffer.isApng(bytes))) {
            return ImageResult(bytes, null, Outcome.COPIED_ANIMATED)
        }
        val enc = try {
            codec.transcode(bytes, kind, settings)
        } catch (e: OutOfMemoryError) {
            null
        } catch (e: Exception) {
            null
        } ?: return ImageResult(bytes, null, Outcome.FAILED)
        val limit = bytes.size.toLong() * (100 - settings.minSavingsPercent) / 100
        return if (enc.bytes.size <= limit) ImageResult(enc.bytes, enc.format, Outcome.CONVERTED)
        else ImageResult(bytes, null, Outcome.KEPT_NOT_SMALLER)
    }
}

/**
 * Reads entries in order, re-encodes images on [parallelism] worker threads, and writes a new ZIP in the
 * original order. At most [parallelism] extracted entries wait on disk in [workDir] at any time.
 */
class CompressionPipeline(
    private val codec: ImageCodec,
    private val settings: CompressionSettings,
    private val workDir: File,
    private val parallelism: Int = 2,
    private val maxImageBytes: Long = 150L shl 20,
) {
    private class Item(val name: String, val outcome: Outcome, val bytes: ByteArray?, val file: File?, val inSize: Long, val store: Boolean)

    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun run(source: ArchiveSource, out: OutputStream, onProgress: suspend (Progress) -> Unit = {}): Report = coroutineScope {
        workDir.mkdirs()
        val total = source.list().count { !it.isDirectory && NameUtils.sanitize(it.name)?.let { n -> !NameUtils.isJunk(n) } == true }
        val pending = Channel<Deferred<Item>>(capacity = parallelism)
        val pool = Dispatchers.Default.limitedParallelism(parallelism)
        var junk = 0

        launch(Dispatchers.IO) {
            var failure: Throwable? = null
            try {
                var seq = 0
                source.forEach { info, stream ->
                    val name = NameUtils.sanitize(info.name)
                    if (name == null || NameUtils.isJunk(name)) {
                        if (name != null) junk++
                        return@forEach true
                    }
                    val tmp = File(workDir, "entry-${seq++}")
                    tmp.outputStream().use { stream.copyTo(it, 64 * 1024) }
                    pending.send(async(pool) { process(name, tmp) })
                    true
                }
            } catch (t: Throwable) {
                failure = t
                throw t
            } finally {
                pending.close(failure)
            }
        }

        val zip = ZipOutputStream(out)
        val names = NameAllocator()
        var r = Report()
        var done = 0
        for (deferred in pending) {
            val item = deferred.await()
            val name = names.allocate(item.name)
            val written = write(zip, name, item)
            done++
            r = when (item.outcome) {
                Outcome.CONVERTED -> r.copy(converted = r.converted + 1)
                Outcome.KEPT_NOT_SMALLER -> r.copy(keptNotSmaller = r.keptNotSmaller + 1)
                Outcome.COPIED_ANIMATED -> r.copy(copiedAnimated = r.copiedAnimated + 1)
                Outcome.COPIED_OTHER -> r.copy(copiedOther = r.copiedOther + 1)
                Outcome.FAILED -> r.copy(failed = r.failed + 1)
            }.let { it.copy(bytesIn = it.bytesIn + item.inSize, bytesOut = it.bytesOut + written) }
            onProgress(Progress(done, total, r.bytesIn, r.bytesOut, name))
        }
        zip.finish()
        zip.flush()
        r.copy(junkRemoved = junk)
    }

    private fun process(name: String, file: File): Item {
        val size = file.length()
        val header = ByteArray(ImageSniffer.HEADER_BYTES)
        val n = file.inputStream().use { Archives.readUpTo(it, header) }
        val kind = ImageSniffer.sniff(header, n)
        if (!kind.isImage) return Item(name, Outcome.COPIED_OTHER, null, file, size, store = false)
        if (!kind.convertible) return Item(name, Outcome.COPIED_ANIMATED, null, file, size, store = true)
        if (size > maxImageBytes) return Item(name, Outcome.FAILED, null, file, size, store = true)
        val bytes = file.readBytes()
        file.delete()
        val result = ImageStep.apply(codec, bytes, kind, settings)
        val outName = result.format?.let { NameUtils.replaceExtension(name, it.ext) } ?: name
        return Item(outName, result.outcome, result.bytes, null, size, store = true)
    }

    private fun write(zip: ZipOutputStream, name: String, item: Item): Long {
        val entry = ZipEntry(name)
        val bytes = item.bytes
        if (bytes != null) {
            entry.method = ZipEntry.STORED
            entry.size = bytes.size.toLong()
            entry.compressedSize = bytes.size.toLong()
            entry.crc = CRC32().apply { update(bytes) }.value
            zip.putNextEntry(entry)
            zip.write(bytes)
            zip.closeEntry()
            return bytes.size.toLong()
        }
        val file = item.file!!
        try {
            if (item.store) {
                val crc = CRC32()
                file.inputStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val r = input.read(buf)
                        if (r < 0) break
                        crc.update(buf, 0, r)
                    }
                }
                entry.method = ZipEntry.STORED
                entry.size = file.length()
                entry.compressedSize = file.length()
                entry.crc = crc.value
            } else {
                entry.method = ZipEntry.DEFLATED
            }
            zip.putNextEntry(entry)
            file.inputStream().use { it.copyTo(zip, 64 * 1024) }
            zip.closeEntry()
            return file.length()
        } finally {
            file.delete()
        }
    }
}
