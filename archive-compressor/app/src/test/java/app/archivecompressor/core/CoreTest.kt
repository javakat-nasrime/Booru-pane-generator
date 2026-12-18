package app.archivecompressor.core

import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

private val JPEG_HEAD = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
private val PNG_HEAD = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte(), 0x1A, '\n'.code.toByte())

private fun image(head: ByteArray, size: Int) = head + ByteArray(size - head.size) { (it % 7).toByte() }

/** Fake codec: output is a quarter of the input, or "fails" on inputs ending in 0x7F. */
private val quarterCodec = ImageCodec { bytes, _, s ->
    if (bytes.last() == 0x7F.toByte()) null else Encoded(ByteArray(bytes.size / 4), s.format)
}

class CoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun sanitizeDropsTraversalAndDrives() {
        assertEquals("evil.jpg", NameUtils.sanitize("../../evil.jpg"))
        assertEquals("a/b.png", NameUtils.sanitize("/a/./b.png"))
        assertEquals("x/y.jpg", NameUtils.sanitize("C:\\x\\y.jpg"))
        assertNull(NameUtils.sanitize("../.."))
    }

    @Test
    fun junkAndExtensions() {
        assertTrue(NameUtils.isJunk("__MACOSX/a/._p1.jpg"))
        assertTrue(NameUtils.isJunk("ch1/.DS_Store"))
        assertFalse(NameUtils.isJunk("ch1/p1.jpg"))
        assertEquals("a.b/c.webp", NameUtils.replaceExtension("a.b/c.png", "webp"))
        assertEquals("a.b/c.webp", NameUtils.replaceExtension("a.b/c", "webp"))
    }

    @Test
    fun allocatorDedupesCaseInsensitively() {
        val a = NameAllocator()
        assertEquals("p/1.webp", a.allocate("p/1.webp"))
        assertEquals("p/1 (2).webp", a.allocate("p/1.WEBP".lowercase()))
        assertEquals("P/1 (3).webp", a.allocate("P/1.webp"))
    }

    @Test
    fun sizing() {
        assertEquals(1000 to 1500, Sizing.targetSize(2000, 3000, 1000))
        assertEquals(800 to 30000, Sizing.targetSize(800, 30000, 2000)) // tall strip keeps its width
        assertEquals(2000 to 3000, Sizing.targetSize(2000, 3000, 0))
        assertEquals(2, Sizing.sampleSize(4000, 6000, 1500, 2250))
        assertEquals(1, Sizing.sampleSize(2000, 3000, 1500, 2250))
    }

    @Test
    fun sniffing() {
        assertEquals(ImageKind.JPEG, ImageSniffer.sniff(JPEG_HEAD))
        assertEquals(ImageKind.PNG, ImageSniffer.sniff(PNG_HEAD))
        assertEquals(ImageKind.GIF, ImageSniffer.sniff("GIF89a".toByteArray()))
        val webp = "RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".toByteArray(Charsets.ISO_8859_1) + ByteArray(16)
        assertEquals(ImageKind.WEBP, ImageSniffer.sniff(webp))
        val anim = "RIFF\u0000\u0000\u0000\u0000WEBPVP8X".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(10, 0, 0, 0, 0x12) + ByteArray(11)
        assertEquals(ImageKind.ANIMATED_WEBP, ImageSniffer.sniff(anim))
        assertEquals(ImageKind.AVIF, ImageSniffer.sniff(byteArrayOf(0, 0, 0, 0x1C) + "ftypavif".toByteArray()))
        assertEquals(ImageKind.NONE, ImageSniffer.sniff("hello world".toByteArray()))
    }

    @Test
    fun apngDetection() {
        fun chunk(type: String, len: Int) = byteArrayOf(0, 0, 0, len.toByte()) + type.toByteArray() + ByteArray(len + 4)
        assertTrue(ImageSniffer.isApng(PNG_HEAD + chunk("IHDR", 13) + chunk("acTL", 8) + chunk("IDAT", 2)))
        assertFalse(ImageSniffer.isApng(PNG_HEAD + chunk("IHDR", 13) + chunk("IDAT", 2) + chunk("acTL", 8)))
    }

    private fun buildZip(file: File, entries: List<Pair<String, ByteArray>>) {
        ZipOutputStream(file.outputStream()).use { z ->
            for ((name, data) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(data)
                z.closeEntry()
            }
        }
    }

    private val sampleEntries = listOf(
        "ch1/" to ByteArray(0),
        "ch1/001.png" to image(PNG_HEAD, 4000),
        "ch1/001.jpg" to image(JPEG_HEAD, 4000),        // collides with 001.png after conversion
        "ch1/002.jpg" to image(JPEG_HEAD, 4000).also { it[it.lastIndex] = 0x7F }, // codec fails
        "ch1/anim.gif" to "GIF89a".toByteArray() + ByteArray(100),
        "notes.txt" to "hello".toByteArray(),
        "__MACOSX/ch1/._001.png" to ByteArray(10),
        "../escape.jpg" to image(JPEG_HEAD, 4000),
    )

    private fun runPipeline(source: ArchiveSource, codec: ImageCodec = quarterCodec): Pair<Report, File> {
        val out = tmp.newFile("out-${System.nanoTime()}.zip")
        val pipeline = CompressionPipeline(codec, CompressionSettings(OutputFormat.WEBP, 80, 2000), tmp.newFolder())
        val progress = mutableListOf<Progress>()
        val report = runBlocking { out.outputStream().use { pipeline.run(source, it) { p -> progress += p } } }
        assertEquals(report.converted + report.keptNotSmaller + report.copiedAnimated + report.copiedOther + report.failed, progress.last().done)
        assertEquals(progress.last().total, progress.last().done)
        return report to out
    }

    @Test
    fun zipPipeline() {
        val input = tmp.newFile("in.zip")
        buildZip(input, sampleEntries)
        val (report, out) = Archives.open(input, Archives.detect(input), tmp.newFolder()).use { runPipeline(it) }

        assertEquals(3, report.converted)
        assertEquals(1, report.failed)
        assertEquals(1, report.copiedAnimated)
        assertEquals(1, report.copiedOther)
        assertEquals(1, report.junkRemoved)

        ZipFile(out).use { z ->
            val names = z.entries().toList().map { it.name }
            assertEquals(listOf("ch1/001.webp", "ch1/001 (2).webp", "ch1/002.jpg", "ch1/anim.gif", "notes.txt", "escape.webp"), names)
            assertEquals(1000, z.getEntry("ch1/001.webp").size)
            assertEquals(4000, z.getEntry("ch1/002.jpg").size)
            assertEquals("hello", z.getInputStream(z.getEntry("notes.txt")).readBytes().decodeToString())
            assertEquals(ZipEntry.STORED, z.getEntry("ch1/001.webp").method)
        }
    }

    @Test
    fun keepsOriginalWhenNotSmallerEnough() {
        val input = tmp.newFile("in2.zip")
        buildZip(input, listOf("a.jpg" to image(JPEG_HEAD, 1000)))
        val almostSame = ImageCodec { bytes, _, s -> Encoded(ByteArray(bytes.size * 95 / 100), s.format) }
        val (report, out) = Archives.open(input, ArchiveType.ZIP, tmp.newFolder()).use { runPipeline(it, almostSame) }
        assertEquals(1, report.keptNotSmaller)
        ZipFile(out).use { z -> assertEquals(1000, z.getEntry("a.jpg").size) }
    }

    @Test
    fun sevenZipPipelineAndSampling() {
        val input = tmp.newFile("in.7z")
        SevenZOutputFile(input).use { sz ->
            for ((name, data) in sampleEntries) {
                val entry = sz.createArchiveEntry(File(name), name)
                entry.isDirectory = name.endsWith("/")
                sz.putArchiveEntry(entry)
                if (!entry.isDirectory) sz.write(data)
                sz.closeArchiveEntry()
            }
        }
        assertEquals(ArchiveType.SEVEN_Z, Archives.detect(input))

        val (scan, samples) = Archives.open(input, ArchiveType.SEVEN_Z, tmp.newFolder()).use { src ->
            Scanner.scan(src, ArchiveType.SEVEN_Z, input.length()) to runBlocking { Scanner.samples(src) }
        }
        assertEquals(4, scan.convertibleCount)
        assertEquals(1, scan.junkCount)
        assertEquals(4, samples.size)
        assertTrue(Scanner.estimate(scan, samples, quarterCodec, CompressionSettings()) < input.length())

        val (report, _) = Archives.open(input, ArchiveType.SEVEN_Z, tmp.newFolder()).use { runPipeline(it) }
        assertEquals(3, report.converted)
        assertEquals(1, report.failed)
    }

    @Test
    fun rejectsRar5AndJunk() {
        val rar5 = tmp.newFile("a.rar").apply { writeBytes(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00)) }
        val e = runCatching { Archives.detect(rar5) }.exceptionOrNull()
        assertTrue(e is UnsupportedArchiveException && e.message!!.contains("RAR5"))
        val txt = tmp.newFile("a.txt").apply { writeText("nope") }
        assertTrue(runCatching { Archives.detect(txt) }.exceptionOrNull() is UnsupportedArchiveException)
    }

    @Test
    fun formatsBytes() {
        assertEquals("512 B", formatBytes(512))
        assertEquals("1.5 MB", formatBytes(1536L * 1024))
        assertEquals("412 MB", formatBytes(412L shl 20))
    }
}
