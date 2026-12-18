package app.archivecompressor.core

/** Part of one page drawn into a strip piece: source rows [srcTop, srcBottom) scaled to [dstHeight] rows. */
data class Slice(val item: PlanItem, val srcTop: Int, val srcBottom: Int, val dstHeight: Int)

/** One output image of a long strip. */
data class Piece(val outPath: String, val width: Int, val height: Int, val gap: Int, val slices: List<Slice>)

object StripLayout {
    /** Pages that can be stitched: static images with a known size. Everything else is copied as a file. */
    fun stitchable(item: PlanItem) = item.kind.convertible && item.width > 0 && item.height > 0

    /** Most common width among portrait pages (all pages if there are none; ties go to the narrower width), limited by [maxShortEdge]. */
    fun autoWidth(items: List<PlanItem>, maxShortEdge: Int): Int {
        val portrait = items.filter { it.height >= it.width }.ifEmpty { items }
        val mode = portrait.groupingBy { it.width }.eachCount().maxWithOrNull(compareBy({ it.value }, { -it.key }))?.key ?: 1080
        return if (maxShortEdge > 0) minOf(mode, maxShortEdge) else mode
    }

    /** Height limit for one piece: the format's limit, and a bitmap that fits in a quarter of the heap. */
    fun maxHeight(format: OutputFormat, width: Int, maxMemory: Long): Int {
        val formatLimit = if (format == OutputFormat.WEBP) 16000 else 20000
        val memLimit = (maxMemory / 4 / 4 / maxOf(1, width)).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        return maxOf(1000, minOf(formatLimit, memLimit))
    }

    fun layout(
        items: List<PlanItem>,
        options: OutputOptions,
        settings: CompressionSettings,
        maxHeightFor: (width: Int) -> Int,
    ): List<Piece> {
        val pages = items.filter(::stitchable)
        val groups: List<Pair<String, List<PlanItem>>> = if (options.split == StripSplit.PER_FOLDER) {
            val out = mutableListOf<Pair<String, MutableList<PlanItem>>>()
            for (p in pages) {
                val folder = p.outPath.substringBeforeLast('/', "")
                if (out.isEmpty() || out.last().first != folder) out += folder to mutableListOf()
                out.last().second += p
            }
            out
        } else listOf("" to pages)

        val pieces = mutableListOf<Piece>()
        val usedPrefixes = NameAllocator()
        for ((folder, group) in groups) {
            if (group.isEmpty()) continue
            val width = if (options.stripWidth > 0) options.stripWidth else autoWidth(group, settings.maxShortEdge)
            val limit = maxHeightFor(width)
            val groupPieces = mutableListOf<MutableList<Slice>>()
            var current = mutableListOf<Slice>()
            var height = 0
            for (page in group) {
                val scale = width.toDouble() / page.width
                val scaled = maxOf(1, Math.round(page.height * scale).toInt())
                val parts = (scaled + limit - 1) / limit
                for (k in 0 until parts) {
                    val dTop = k * limit
                    val dBottom = minOf(scaled, dTop + limit)
                    val sTop = minOf(page.height - 1, (dTop / scale).toInt())
                    val sBottom = if (k == parts - 1) page.height else maxOf(sTop + 1, minOf(page.height, (dBottom / scale).toInt()))
                    val slice = Slice(page, sTop, sBottom, dBottom - dTop)
                    val add = (if (current.isEmpty()) 0 else options.gap) + slice.dstHeight
                    if (current.isNotEmpty() && height + add > limit) {
                        groupPieces += current
                        current = mutableListOf()
                        height = 0
                    }
                    height += (if (current.isEmpty()) 0 else options.gap) + slice.dstHeight
                    current += slice
                }
            }
            if (current.isNotEmpty()) groupPieces += current
            val pad = maxOf(3, groupPieces.size.toString().length)
            val prefix = usedPrefixes.allocate(if (folder.isEmpty()) "strip" else "$folder/strip")
            groupPieces.forEachIndexed { i, slices ->
                val h = slices.sumOf { it.dstHeight } + options.gap * (slices.size - 1)
                pieces += Piece("${prefix}_${(i + 1).toString().padStart(pad, '0')}.${settings.format.ext}", width, h, options.gap, slices)
            }
        }
        return pieces
    }
}
