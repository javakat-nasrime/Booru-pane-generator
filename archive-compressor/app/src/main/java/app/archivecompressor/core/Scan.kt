package app.archivecompressor.core

data class ScanResult(
    val type: ArchiveType,
    val archiveBytes: Long,
    val fileCount: Int,
    /** Count per image format label, from file extensions. */
    val imageCounts: Map<String, Int>,
    val convertibleCount: Int,
    val convertibleBytes: Long,
    val junkCount: Int,
)

class Sample(val bytes: ByteArray, val kind: ImageKind)

object Scanner {
    fun scan(source: ArchiveSource, type: ArchiveType, archiveBytes: Long): ScanResult {
        val files = source.list().filter { !it.isDirectory }
        val counts = linkedMapOf<String, Int>()
        var convertible = 0
        var convertibleBytes = 0L
        var junk = 0
        var fileCount = 0
        for (e in files) {
            val name = NameUtils.sanitize(e.name) ?: continue
            if (NameUtils.isJunk(name)) { junk++; continue }
            fileCount++
            val kind = ImageSniffer.kindFromName(name)
            if (!kind.isImage) continue
            counts[kind.label] = (counts[kind.label] ?: 0) + 1
            if (kind.convertible) {
                convertible++
                convertibleBytes += e.size
            }
        }
        return ScanResult(type, archiveBytes, fileCount, counts, convertible, convertibleBytes, junk)
    }

    /** Extracts up to [count] convertible images spread evenly through the archive. */
    suspend fun samples(source: ArchiveSource, count: Int = 6, maxBytes: Long = 30L shl 20): List<Sample> {
        val files = source.list().filter { !it.isDirectory }
        val candidates = files.indices.filter { i ->
            val name = NameUtils.sanitize(files[i].name)
            name != null && !NameUtils.isJunk(name) && ImageSniffer.kindFromName(name).convertible && files[i].size in 1..maxBytes
        }
        if (candidates.isEmpty()) return emptyList()
        val picks = if (candidates.size <= count) candidates.toSet()
        else (0 until count).map { candidates[(it * (candidates.size - 1)) / (count - 1)] }.toSet()
        val last = picks.max()
        val out = mutableListOf<Sample>()
        var index = 0
        source.forEach { _, stream ->
            val i = index++
            if (i in picks) {
                val bytes = stream.readBytes()
                val kind = ImageSniffer.sniff(bytes, minOf(bytes.size, ImageSniffer.HEADER_BYTES))
                if (kind.convertible) out += Sample(bytes, kind)
            }
            i < last
        }
        return out
    }

    /** Estimated output archive size, from re-encoding the samples with [settings]. */
    fun estimate(scan: ScanResult, samples: List<Sample>, codec: ImageCodec, settings: CompressionSettings): Long {
        if (samples.isEmpty()) return scan.archiveBytes
        var sumIn = 0L
        var sumOut = 0L
        for (s in samples) {
            sumIn += s.bytes.size
            sumOut += ImageStep.apply(codec, s.bytes, s.kind, settings).bytes.size
        }
        val ratio = sumOut.toDouble() / sumIn
        val saved = (scan.convertibleBytes * (1 - ratio)).toLong()
        return (scan.archiveBytes - saved).coerceAtLeast(0)
    }
}
