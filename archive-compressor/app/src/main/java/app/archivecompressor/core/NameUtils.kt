package app.archivecompressor.core

object NameUtils {
    /** Normalises an entry path and drops anything that could escape the archive root. Null if nothing is left. */
    fun sanitize(raw: String): String? {
        val parts = raw.replace('\\', '/').split('/')
            .filter { it.isNotEmpty() && it != "." && it != ".." }
            .map { it.replace(Regex("[\\u0000-\\u001f]"), "_") }
            .toMutableList()
        if (parts.isNotEmpty() && parts[0].length == 2 && parts[0][1] == ':') parts.removeAt(0)
        return parts.joinToString("/").ifEmpty { null }
    }

    /** macOS and Windows metadata that should not be carried into the output. */
    fun isJunk(path: String): Boolean {
        val base = path.substringAfterLast('/')
        return path.startsWith("__MACOSX/") || base == ".DS_Store" || base.startsWith("._") ||
            base.equals("Thumbs.db", ignoreCase = true) || base.equals("desktop.ini", ignoreCase = true)
    }

    fun replaceExtension(path: String, ext: String): String {
        val slash = path.lastIndexOf('/')
        val dot = path.lastIndexOf('.')
        val stem = if (dot > slash + 1) path.substring(0, dot) else path
        return "$stem.$ext"
    }
}

/** Hands out unique entry names, case-insensitively, by adding " (2)", " (3)", … before the extension. */
class NameAllocator {
    private val used = HashSet<String>()

    fun allocate(path: String): String {
        if (used.add(path.lowercase())) return path
        val slash = path.lastIndexOf('/')
        val dot = path.lastIndexOf('.').takeIf { it > slash + 1 } ?: path.length
        val stem = path.substring(0, dot)
        val ext = path.substring(dot)
        var n = 2
        while (true) {
            val candidate = "$stem ($n)$ext"
            if (used.add(candidate.lowercase())) return candidate
            n++
        }
    }
}
