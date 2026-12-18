package app.archivecompressor.core

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class Encoded(val bytes: ByteArray, val format: OutputFormat)

/** Decodes and re-encodes one image. Returns null when the image can't be decoded or encoded. */
fun interface ImageCodec {
    fun transcode(bytes: ByteArray, kind: ImageKind, settings: CompressionSettings): Encoded?
}

class Rendered(val encoded: Encoded, val failedPages: Int)

/** Draws the slices of one strip piece onto a canvas and encodes it. Null if the piece can't be built at all. */
fun interface StripRenderer {
    fun render(piece: Piece, open: (Int) -> InputStream, gapColor: Int, settings: CompressionSettings): Rendered?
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
    val excluded: Int = 0,
    val strips: Int = 0,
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
 * Writes a new ZIP from a [Plan]'s items, in plan order. Pages are re-encoded on [parallelism] threads;
 * strip pieces are rendered one at a time because each holds a large bitmap.
 */
class CompressionPipeline(
    private val codec: ImageCodec,
    private val renderer: StripRenderer?,
    private val settings: CompressionSettings,
    private val options: OutputOptions,
    private val parallelism: Int = 2,
    private val maxImageBytes: Long = 150L shl 20,
) {
    private sealed interface Job {
        class Page(val item: PlanItem) : Job
        class Strip(val piece: Piece) : Job
        class Copy(val item: PlanItem) : Job
    }

    /** One ZIP entry to write: either [bytes], or a copy of archive file [copyId]. */
    private class Entry(val name: String, val bytes: ByteArray?, val copyId: Int?, val store: Boolean)

    private class Done(val entries: List<Entry>, val inSize: Long, val counts: (Report) -> Report)

    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun run(
        access: EntryAccess,
        items: List<PlanItem>,
        maxHeightFor: (Int) -> Int,
        out: OutputStream,
        onProgress: suspend (Progress) -> Unit = {},
    ): Report = coroutineScope {
        val jobs: List<Job> = if (options.strip && renderer != null) {
            StripLayout.layout(items, options, settings, maxHeightFor).map { Job.Strip(it) } +
                items.filterNot(StripLayout::stitchable).map { Job.Copy(it) }
        } else items.map { Job.Page(it) }

        val width = if (options.strip) 1 else parallelism
        val pool = Dispatchers.Default.limitedParallelism(width)
        val pending = Channel<Deferred<Done>>(capacity = width)
        launch {
            var failure: Throwable? = null
            try {
                for (job in jobs) pending.send(async(pool) { execute(access, job) })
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
            val result = deferred.await()
            var written = 0L
            var last = ""
            for (e in result.entries) {
                last = names.allocate(e.name)
                written += write(zip, access, last, e)
            }
            done++
            r = result.counts(r).let { it.copy(bytesIn = it.bytesIn + result.inSize, bytesOut = it.bytesOut + written) }
            onProgress(Progress(done, jobs.size, r.bytesIn, r.bytesOut, last))
        }
        zip.finish()
        zip.flush()
        r
    }

    private fun execute(access: EntryAccess, job: Job): Done = when (job) {
        is Job.Copy -> copy(job.item)
        is Job.Page -> page(access, job.item)
        is Job.Strip -> strip(access, job.piece)
    }

    private fun copy(item: PlanItem): Done {
        val image = item.kind.isImage
        return Done(listOf(Entry(item.outPath, null, item.id, store = image)), item.size) {
            when {
                !image -> it.copy(copiedOther = it.copiedOther + 1)
                item.kind.convertible -> it.copy(failed = it.failed + 1)
                else -> it.copy(copiedAnimated = it.copiedAnimated + 1)
            }
        }
    }

    private fun page(access: EntryAccess, item: PlanItem): Done {
        if (!item.kind.convertible || item.size > maxImageBytes) return copy(item)
        val bytes = access.open(item.id).use { it.readBytes() }
        val result = ImageStep.apply(codec, bytes, item.kind, settings)
        val name = result.format?.let { NameUtils.replaceExtension(item.outPath, it.ext) } ?: item.outPath
        return Done(listOf(Entry(name, result.bytes, null, store = true)), bytes.size.toLong()) {
            when (result.outcome) {
                Outcome.CONVERTED -> it.copy(converted = it.converted + 1)
                Outcome.KEPT_NOT_SMALLER -> it.copy(keptNotSmaller = it.keptNotSmaller + 1)
                Outcome.COPIED_ANIMATED -> it.copy(copiedAnimated = it.copiedAnimated + 1)
                Outcome.COPIED_OTHER -> it.copy(copiedOther = it.copiedOther + 1)
                Outcome.FAILED -> it.copy(failed = it.failed + 1)
            }
        }
    }

    private fun strip(access: EntryAccess, piece: Piece): Done {
        val pages = piece.slices.map { it.item }.distinctBy { it.id }
        val inSize = pages.sumOf { it.size }
        val rendered = try {
            renderer!!.render(piece, access::open, options.gapColor.argb, settings)
        } catch (e: OutOfMemoryError) {
            null
        }
        if (rendered == null) {
            // Couldn't build this piece: keep its pages as separate original files.
            return Done(pages.map { Entry(it.outPath, null, it.id, store = true) }, inSize) {
                it.copy(failed = it.failed + pages.size)
            }
        }
        val name = NameUtils.replaceExtension(piece.outPath, rendered.encoded.format.ext)
        return Done(listOf(Entry(name, rendered.encoded.bytes, null, store = true)), inSize) {
            it.copy(
                strips = it.strips + 1,
                converted = it.converted + pages.size - rendered.failedPages,
                failed = it.failed + rendered.failedPages,
            )
        }
    }

    private fun write(zip: ZipOutputStream, access: EntryAccess, name: String, e: Entry): Long {
        val entry = ZipEntry(name)
        val bytes = e.bytes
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
        val id = e.copyId!!
        if (e.store) {
            val crc = CRC32()
            var size = 0L
            access.open(id).use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val r = input.read(buf)
                    if (r < 0) break
                    crc.update(buf, 0, r)
                    size += r
                }
            }
            entry.method = ZipEntry.STORED
            entry.size = size
            entry.compressedSize = size
            entry.crc = crc.value
        } else {
            entry.method = ZipEntry.DEFLATED
        }
        zip.putNextEntry(entry)
        var size = 0L
        access.open(id).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val r = input.read(buf)
                if (r < 0) break
                zip.write(buf, 0, r)
                size += r
            }
        }
        zip.closeEntry()
        return size
    }
}
