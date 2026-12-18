package app.archivecompressor.core

enum class ImageKind(val label: String, val convertible: Boolean) {
    JPEG("JPEG", true),
    PNG("PNG", true),
    WEBP("WebP", true),
    BMP("BMP", true),
    HEIF("HEIF", true),
    AVIF("AVIF", true),
    GIF("GIF", false),
    ANIMATED_WEBP("Animated WebP", false),
    NONE("Other", false);

    val isImage get() = this != NONE
}

object ImageSniffer {
    const val HEADER_BYTES = 32

    fun sniff(h: ByteArray, len: Int = h.size): ImageKind {
        fun at(i: Int) = if (i < len && i < h.size) h[i].toInt() and 0xFF else -1
        fun ascii(off: Int, s: String) = s.indices.all { at(off + it) == s[it].code }
        return when {
            at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF -> ImageKind.JPEG
            at(0) == 0x89 && ascii(1, "PNG\r\n") -> ImageKind.PNG
            ascii(0, "GIF8") -> ImageKind.GIF
            ascii(0, "RIFF") && ascii(8, "WEBP") ->
                if (ascii(12, "VP8X") && at(20) != -1 && (at(20) and 0x02) != 0) ImageKind.ANIMATED_WEBP else ImageKind.WEBP
            ascii(0, "BM") && at(14) in setOf(12, 40, 52, 56, 108, 124) && at(15) == 0 -> ImageKind.BMP
            ascii(4, "ftyp") -> when (String(ByteArray(4) { (at(8 + it).coerceAtLeast(0)).toByte() }, Charsets.US_ASCII)) {
                "avif", "avis" -> ImageKind.AVIF
                "heic", "heix", "hevc", "hevx", "heim", "heis", "mif1", "msf1" -> ImageKind.HEIF
                else -> ImageKind.NONE
            }
            else -> ImageKind.NONE
        }
    }

    /** True when a PNG holds an acTL chunk before its first IDAT, i.e. it is an animated PNG. */
    fun isApng(png: ByteArray): Boolean {
        var off = 8
        while (off + 8 <= png.size) {
            val length = ((png[off].toInt() and 0xFF) shl 24) or ((png[off + 1].toInt() and 0xFF) shl 16) or
                ((png[off + 2].toInt() and 0xFF) shl 8) or (png[off + 3].toInt() and 0xFF)
            val type = String(png, off + 4, 4, Charsets.US_ASCII)
            if (type == "acTL") return true
            if (type == "IDAT" || length < 0) return false
            off += 12 + length
        }
        return false
    }

    /** Classification by file extension, used for the quick scan before anything is extracted. */
    fun kindFromName(name: String): ImageKind = when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg", "jpe", "jfif" -> ImageKind.JPEG
        "png" -> ImageKind.PNG
        "webp" -> ImageKind.WEBP
        "bmp" -> ImageKind.BMP
        "heic", "heif" -> ImageKind.HEIF
        "avif" -> ImageKind.AVIF
        "gif" -> ImageKind.GIF
        else -> ImageKind.NONE
    }
}
