package app.archivecompressor.core

/** Totals for the review screen, for the files currently included. */
data class Summary(
    val type: ArchiveType,
    val archiveBytes: Long,
    val fileCount: Int,
    val includedCount: Int,
    /** Count per image format label, included files only. */
    val imageCounts: Map<String, Int>,
    val convertibleCount: Int,
    val convertibleBytes: Long,
    val excludedBytes: Long,
    val junkCount: Int,
)

class Sample(val bytes: ByteArray, val kind: ImageKind)

object Scanner {
    fun summarize(type: ArchiveType, archiveBytes: Long, entries: List<IndexedEntry>, excluded: Set<Int>, junkCount: Int): Summary {
        val counts = linkedMapOf<String, Int>()
        var convertible = 0
        var convertibleBytes = 0L
        var excludedBytes = 0L
        var included = 0
        for (e in entries) {
            if (e.id in excluded) {
                excludedBytes += e.size
                continue
            }
            included++
            if (!e.kind.isImage) continue
            counts[e.kind.label] = (counts[e.kind.label] ?: 0) + 1
            if (e.kind.convertible) {
                convertible++
                convertibleBytes += e.size
            }
        }
        return Summary(type, archiveBytes, entries.size, included, counts, convertible, convertibleBytes, excludedBytes, junkCount)
    }

    /** Reads up to [count] convertible images spread evenly through the archive. */
    fun samples(entries: List<IndexedEntry>, access: EntryAccess, count: Int = 6, maxBytes: Long = 30L shl 20): List<Sample> {
        val candidates = entries.filter { it.kind.convertible && it.size in 1..maxBytes }
        if (candidates.isEmpty()) return emptyList()
        val picks = if (candidates.size <= count) candidates
        else (0 until count).map { candidates[(it * (candidates.size - 1)) / (count - 1)] }.distinct()
        return picks.map { e -> Sample(access.open(e.id).use { it.readBytes() }, e.kind) }
    }

    /** Estimated output archive size, from re-encoding the samples with [settings]. */
    fun estimate(summary: Summary, samples: List<Sample>, codec: ImageCodec, settings: CompressionSettings): Long {
        val base = summary.archiveBytes - summary.excludedBytes
        if (samples.isEmpty()) return base.coerceAtLeast(0)
        var sumIn = 0L
        var sumOut = 0L
        for (s in samples) {
            sumIn += s.bytes.size
            sumOut += ImageStep.apply(codec, s.bytes, s.kind, settings).bytes.size
        }
        val ratio = sumOut.toDouble() / sumIn
        val saved = (summary.convertibleBytes * (1 - ratio)).toLong()
        return (base - saved).coerceAtLeast(0)
    }
}
