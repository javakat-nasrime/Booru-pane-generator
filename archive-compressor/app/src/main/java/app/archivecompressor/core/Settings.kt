package app.archivecompressor.core

enum class OutputFormat(val ext: String, val label: String) {
    WEBP("webp", "WebP"),
    JPEG("jpg", "JPEG"),
}

data class CompressionSettings(
    val format: OutputFormat = OutputFormat.WEBP,
    val quality: Int = 80,
    /** Downscale so the shorter edge is at most this many pixels; 0 keeps the original size. */
    val maxShortEdge: Int = 2000,
    /** Keep the original image unless the re-encoded one is at least this much smaller. */
    val minSavingsPercent: Int = 10,
)

enum class SortOrder(val label: String) { NATURAL("Natural (1, 2, 10)"), ARCHIVE("Archive order") }

enum class StripSplit(val label: String) { PER_FOLDER("One per folder"), CONTINUOUS("Continuous") }

enum class GapColor(val label: String, val argb: Int) {
    WHITE("White", 0xFFFFFFFF.toInt()),
    BLACK("Black", 0xFF000000.toInt()),
}

/** How files are arranged in the output, independent of the image encoding settings. */
data class OutputOptions(
    /** Stitch pages vertically into long strip images instead of writing one file per page. */
    val strip: Boolean = false,
    val order: SortOrder = SortOrder.NATURAL,
    /** Rename images to 0001, 0002… per folder so every reader shows them in the same order (pages only). */
    val renumber: Boolean = true,
    /** Strip width in px; 0 picks the most common page width. */
    val stripWidth: Int = 0,
    val split: StripSplit = StripSplit.PER_FOLDER,
    val gap: Int = 0,
    val gapColor: GapColor = GapColor.WHITE,
)

enum class Preset(val label: String, val description: String, val settings: CompressionSettings?) {
    BALANCED(
        "Balanced",
        "WebP, quality 80, shorter edge up to 2000 px. Large savings with no visible loss on a phone or tablet.",
        CompressionSettings(OutputFormat.WEBP, 80, 2000),
    ),
    SMALLEST(
        "Smallest",
        "WebP, quality 70, shorter edge up to 1400 px. For reading on a phone only.",
        CompressionSettings(OutputFormat.WEBP, 70, 1400),
    ),
    COMPATIBLE(
        "Compatible",
        "JPEG, quality 85, original size. Opens in any viewer.",
        CompressionSettings(OutputFormat.JPEG, 85, 0),
    ),
    CUSTOM("Custom", "Choose the format, quality and size yourself.", null),
}

object Sizing {
    /** Target size after limiting the shorter edge. Never upscales. */
    fun targetSize(width: Int, height: Int, maxShortEdge: Int): Pair<Int, Int> {
        val short = minOf(width, height)
        if (maxShortEdge <= 0 || short <= maxShortEdge) return width to height
        val scale = maxShortEdge.toDouble() / short
        return maxOf(1, Math.round(width * scale).toInt()) to maxOf(1, Math.round(height * scale).toInt())
    }

    /** Largest power-of-two decoder subsampling that keeps the image at or above the target size. */
    fun sampleSize(width: Int, height: Int, targetW: Int, targetH: Int): Int {
        var s = 1
        while (width / (s * 2) >= targetW && height / (s * 2) >= targetH) s *= 2
        return s
    }
}

fun formatBytes(bytes: Long): String {
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var v = bytes.toDouble()
    var i = 0
    while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
    return if (i == 0) "$bytes B" else String.format(java.util.Locale.US, if (v >= 100) "%.0f %s" else "%.1f %s", v, units[i])
}
