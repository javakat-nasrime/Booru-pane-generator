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

    /** Test images carry their pixel size in the last 8 bytes. */
    private fun sized(head: ByteArray, w: Int, h: Int, size: Int = 4000) =
        image(head, size - 8) + java.nio.ByteBuffer.allocate(8).putInt(w).putInt(h).array()

    private val fakeBounds = BoundsReader { input ->
        val b = input.readBytes()
        if (b.size < 8) null else java.nio.ByteBuffer.wrap(b, b.size - 8, 8).let { it.int to it.int }
    }

    private val sampleEntries = listOf(
        "ch1/" to ByteArray(0),
        "ch1/10.png" to sized(PNG_HEAD, 800, 1200),
        "ch1/2.jpg" to sized(JPEG_HEAD, 800, 1200),
        "ch1/1.jpg" to sized(JPEG_HEAD, 800, 1200).also { it[it.size - 9] = 0x7F }, // codec fails on this one
        "ch1/anim.gif" to "GIF89a".toByteArray() + ByteArray(100),
        "notes.txt" to "hello".toByteArray(),
        "__MACOSX/ch1/._10.png" to ByteArray(10),
        "../escape.jpg" to sized(JPEG_HEAD, 800, 1200),
    )

    /** Fake codec: output is a quarter of the input, or "fails" when the byte before the size trailer is 0x7F. */
    private val codec = ImageCodec { bytes, _, s ->
        if (bytes.size > 9 && bytes[bytes.size - 9] == 0x7F.toByte()) null else Encoded(ByteArray(bytes.size / 4), s.format)
    }

    private fun workspace(file: File, type: ArchiveType) = runBlocking { Workspace.build(file, type, tmp.newFolder(), fakeBounds) }

    private fun run(
        ws: Workspace,
        options: OutputOptions,
        excluded: Set<Int> = emptySet(),
        renderer: StripRenderer? = null,
        c: ImageCodec = codec,
        maxHeight: Int = 16000,
    ): Pair<Report, List<String>> {
        val out = tmp.newFile("out-${System.nanoTime()}.zip")
        val pipeline = CompressionPipeline(c, renderer, CompressionSettings(OutputFormat.WEBP, 80, 2000), options)
        val items = Planner.items(ws.entries, excluded, options)
        val progress = mutableListOf<Progress>()
        val report = runBlocking { out.outputStream().use { pipeline.run(ws, items, { maxHeight }, it) { p -> progress += p } } }
        assertEquals(progress.last().total, progress.last().done)
        val names = ZipFile(out).use { z -> z.entries().toList().map { it.name } }
        return report to names
    }

    @Test
    fun naturalOrder() {
        val sorted = listOf("Ch 10/1.jpg", "Ch 2/10.jpg", "Ch 2/2.jpg", "Ch 2/002b.jpg", "ch 1/1.jpg", "Ch 2/10.5.jpg", "Ch 2/11.jpg")
            .sortedWith(NaturalOrder)
        assertEquals(listOf("ch 1/1.jpg", "Ch 2/2.jpg", "Ch 2/002b.jpg", "Ch 2/10.jpg", "Ch 2/10.5.jpg", "Ch 2/11.jpg", "Ch 10/1.jpg"), sorted)
    }

    @Test
    fun zipIndexAndPages() {
        val input = tmp.newFile("in.zip")
        buildZip(input, sampleEntries)
        workspace(input, Archives.detect(input)).use { ws ->
            assertEquals(1, ws.junkCount)
            assertEquals(6, ws.entries.size)
            assertEquals(800 to 1200, ws.entries.first { it.path == "ch1/10.png" }.let { it.width to it.height })
            assertEquals(ImageKind.GIF, ws.entries.first { it.path == "ch1/anim.gif" }.kind)

            // Natural order + renumbering: 1, 2, 10 -> 0001, 0002, 0003; codec fails on 1.jpg so it keeps its bytes.
            val (report, names) = run(ws, OutputOptions(order = SortOrder.NATURAL, renumber = true))
            assertEquals(listOf("ch1/0001.jpg", "ch1/0002.webp", "ch1/0003.webp", "ch1/0004.gif", "0001.webp", "notes.txt"), names)
            assertEquals(3, report.converted)
            assertEquals(1, report.failed)
            assertEquals(1, report.copiedAnimated)
            assertEquals(1, report.copiedOther)

            // Archive order, no renumbering, with exclusions.
            val excluded = ws.entries.filter { it.path == "notes.txt" || it.path == "ch1/anim.gif" }.map { it.id }.toSet()
            val (_, names2) = run(ws, OutputOptions(order = SortOrder.ARCHIVE, renumber = false), excluded)
            assertEquals(listOf("ch1/10.webp", "ch1/2.webp", "ch1/1.jpg", "escape.webp"), names2)
        }
    }

    @Test
    fun keepsOriginalWhenNotSmallerEnough() {
        val input = tmp.newFile("in2.zip")
        buildZip(input, listOf("a.jpg" to sized(JPEG_HEAD, 10, 10, 1000)))
        val almostSame = ImageCodec { bytes, _, s -> Encoded(ByteArray(bytes.size * 95 / 100), s.format) }
        workspace(input, ArchiveType.ZIP).use { ws ->
            val (report, names) = run(ws, OutputOptions(renumber = false), c = almostSame)
            assertEquals(1, report.keptNotSmaller)
            assertEquals(listOf("a.jpg"), names)
        }
    }

    @Test
    fun sevenZipUnpacksAndSamples() {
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
        workspace(input, ArchiveType.SEVEN_Z).use { ws ->
            assertEquals(6, ws.entries.size)
            val summary = Scanner.summarize(ws.type, input.length(), ws.entries, emptySet(), ws.junkCount)
            assertEquals(4, summary.convertibleCount)
            val samples = Scanner.samples(ws.entries, ws)
            assertEquals(4, samples.size)
            assertTrue(Scanner.estimate(summary, samples, codec, CompressionSettings()) < input.length())
            val excludedOne = Scanner.summarize(ws.type, input.length(), ws.entries, setOf(ws.entries.first().id), ws.junkCount)
            assertEquals(5, excludedOne.includedCount)

            val (report, _) = run(ws, OutputOptions())
            assertEquals(3, report.converted)
            assertEquals(1, report.failed)
        }
    }

    @Test
    fun planRoundTrip() {
        val plan = Plan(
            ArchiveType.RAR, "/in", "/ex", "Vol 1.cbr", CompressionSettings(OutputFormat.JPEG, 77, 1400),
            OutputOptions(strip = true, order = SortOrder.ARCHIVE, stripWidth = 1080, gap = 16, gapColor = GapColor.BLACK),
            listOf(PlanItem(3, "a/0001.jpg", 123, ImageKind.JPEG, 800, 1200)),
        )
        val f = tmp.newFile("p.plan")
        PlanIO.write(plan, f)
        assertEquals(plan, PlanIO.read(f))
    }

    private fun item(id: Int, path: String, w: Int, h: Int) = PlanItem(id, path, 1000, ImageKind.JPEG, w, h)

    @Test
    fun stripLayoutPacksPagesAndSplitsTallOnes() {
        val items = listOf(
            item(0, "c1/1.jpg", 800, 1200), item(1, "c1/2.jpg", 1600, 2400), // scaled to 800 x 1200
            item(2, "c1/3.jpg", 800, 1200),
            item(3, "c2/1.jpg", 800, 5000), // taller than the limit: split in two slices
            PlanItem(4, "c2/x.gif", 10, ImageKind.GIF, 10, 10), // not stitchable
        )
        val settings = CompressionSettings(OutputFormat.WEBP, 80, 0)
        val pieces = StripLayout.layout(items, OutputOptions(strip = true, gap = 10), settings) { 2500 }
        assertEquals(listOf("c1/strip_001.webp", "c1/strip_002.webp", "c2/strip_001.webp", "c2/strip_002.webp"), pieces.map { it.outPath })
        assertEquals(2410, pieces[0].height) // two pages + one gap
        assertEquals(listOf(0, 1), pieces[0].slices.map { it.item.id })
        assertEquals(2500, pieces[2].height)
        assertEquals(0 to 2500, pieces[2].slices.single().let { it.srcTop to it.srcBottom })
        assertEquals(2500 to 5000, pieces[3].slices.single().let { it.srcTop to it.srcBottom })
        assertTrue(pieces.all { it.width == 800 })

        val continuous = StripLayout.layout(items, OutputOptions(strip = true, split = StripSplit.CONTINUOUS), settings) { 100_000 }
        assertEquals(listOf("strip_001.webp"), continuous.map { it.outPath })
        assertEquals(1200 * 3 + 5000, continuous.single().height)
    }

    @Test
    fun autoWidthUsesCommonPortraitWidthCappedByMaxSize() {
        val items = listOf(item(0, "1", 1000, 1500), item(1, "2", 1000, 1500), item(2, "3", 2000, 1500), item(3, "4", 900, 1400))
        assertEquals(1000, StripLayout.autoWidth(items, 0))
        assertEquals(800, StripLayout.autoWidth(items, 800))
    }

    @Test
    fun stripPipeline() {
        val input = tmp.newFile("strip.zip")
        buildZip(input, sampleEntries)
        val rendered = mutableListOf<Piece>()
        val renderer = StripRenderer { piece, open, _, s ->
            piece.slices.forEach { open(it.item.id).close() }
            rendered += piece
            Rendered(Encoded(ByteArray(100), s.format), 0)
        }
        workspace(input, ArchiveType.ZIP).use { ws ->
            val (report, names) = run(ws, OutputOptions(strip = true), renderer = renderer, maxHeight = 2500)
            // ch1 has 3 pages of 1200 px: two fit in 2500, the third starts a new piece; escape.jpg is in the top level.
            assertEquals(listOf("ch1/strip_001.webp", "ch1/strip_002.webp", "strip_001.webp", "ch1/anim.gif", "notes.txt"), names)
            assertEquals(3, report.strips)
            assertEquals(4, report.converted)
            assertEquals(listOf(listOf("ch1/1.jpg", "ch1/2.jpg"), listOf("ch1/10.png")), rendered.take(2).map { p -> p.slices.map { it.item.outPath } })
        }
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
