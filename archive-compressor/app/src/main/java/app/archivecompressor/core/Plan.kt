package app.archivecompressor.core

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/** One included file, in output order, with the name it gets in the new archive (extension may still change). */
data class PlanItem(
    val id: Int,
    val outPath: String,
    val size: Long,
    val kind: ImageKind,
    val width: Int,
    val height: Int,
)

/** Everything the background job needs; saved to a file because WorkManager input is limited to 10 KB. */
data class Plan(
    val type: ArchiveType,
    val inputPath: String,
    val extractDir: String,
    val name: String,
    val settings: CompressionSettings,
    val options: OutputOptions,
    val items: List<PlanItem>,
)

object Planner {
    fun order(entries: List<IndexedEntry>, order: SortOrder): List<IndexedEntry> =
        if (order == SortOrder.NATURAL) entries.sortedWith { a, b -> NaturalOrder.compare(a.path, b.path) } else entries

    fun items(entries: List<IndexedEntry>, excluded: Set<Int>, options: OutputOptions): List<PlanItem> {
        val ordered = order(entries.filter { it.id !in excluded }, options.order)
        val renumber = options.renumber && !options.strip
        val perFolder = ordered.filter { it.kind.isImage }.groupingBy { it.folder }.eachCount()
        val counters = HashMap<String, Int>()
        return ordered.map { e ->
            val out = if (renumber && e.kind.isImage) {
                val n = (counters[e.folder] ?: 0) + 1
                counters[e.folder] = n
                val pad = maxOf(4, perFolder.getValue(e.folder).toString().length)
                val ext = e.fileName.substringAfterLast('.', "").lowercase().ifEmpty { defaultExt(e.kind) }
                val name = "${n.toString().padStart(pad, '0')}.$ext"
                if (e.folder.isEmpty()) name else "${e.folder}/$name"
            } else e.path
            PlanItem(e.id, out, e.size, e.kind, e.width, e.height)
        }
    }

    private fun defaultExt(kind: ImageKind) = when (kind) {
        ImageKind.JPEG -> "jpg"
        ImageKind.PNG -> "png"
        ImageKind.WEBP, ImageKind.ANIMATED_WEBP -> "webp"
        ImageKind.BMP -> "bmp"
        ImageKind.HEIF -> "heic"
        ImageKind.AVIF -> "avif"
        ImageKind.GIF -> "gif"
        ImageKind.NONE -> "bin"
    }
}

object PlanIO {
    private const val VERSION = 1

    fun write(plan: Plan, file: File) {
        DataOutputStream(file.outputStream().buffered()).use { o ->
            o.writeInt(VERSION)
            o.writeUTF(plan.type.name)
            o.writeUTF(plan.inputPath)
            o.writeUTF(plan.extractDir)
            o.writeUTF(plan.name)
            with(plan.settings) {
                o.writeUTF(format.name); o.writeInt(quality); o.writeInt(maxShortEdge); o.writeInt(minSavingsPercent)
            }
            with(plan.options) {
                o.writeBoolean(strip); o.writeUTF(order.name); o.writeBoolean(renumber)
                o.writeInt(stripWidth); o.writeUTF(split.name); o.writeInt(gap); o.writeUTF(gapColor.name)
            }
            o.writeInt(plan.items.size)
            for (it in plan.items) {
                o.writeInt(it.id); o.writeUTF(it.outPath); o.writeLong(it.size); o.writeUTF(it.kind.name)
                o.writeInt(it.width); o.writeInt(it.height)
            }
        }
    }

    fun read(file: File): Plan = DataInputStream(file.inputStream().buffered()).use { i ->
        require(i.readInt() == VERSION) { "Unknown plan version" }
        val type = ArchiveType.valueOf(i.readUTF())
        val input = i.readUTF()
        val extract = i.readUTF()
        val name = i.readUTF()
        val settings = CompressionSettings(OutputFormat.valueOf(i.readUTF()), i.readInt(), i.readInt(), i.readInt())
        val options = OutputOptions(
            strip = i.readBoolean(), order = SortOrder.valueOf(i.readUTF()), renumber = i.readBoolean(),
            stripWidth = i.readInt(), split = StripSplit.valueOf(i.readUTF()), gap = i.readInt(), gapColor = GapColor.valueOf(i.readUTF()),
        )
        val items = List(i.readInt()) {
            PlanItem(i.readInt(), i.readUTF(), i.readLong(), ImageKind.valueOf(i.readUTF()), i.readInt(), i.readInt())
        }
        Plan(type, input, extract, name, settings, options, items)
    }
}
