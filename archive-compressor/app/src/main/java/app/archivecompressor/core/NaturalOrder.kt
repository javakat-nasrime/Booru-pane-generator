package app.archivecompressor.core

/**
 * Orders paths the way people number pages: folder by folder, digit runs compared as numbers
 * ("2" < "10", "002" = "2"), text compared case-insensitively. In the file name the stem is compared
 * before the extension, so "10" < "10.5" < "11".
 */
object NaturalOrder : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        val pa = a.split('/')
        val pb = b.split('/')
        val n = minOf(pa.size, pb.size)
        for (i in 0 until n) {
            val lastA = i == pa.lastIndex
            val lastB = i == pb.lastIndex
            val c = if (lastA && lastB) compareFileNames(pa[i], pb[i]) else compareSegment(pa[i], pb[i])
            if (c != 0) return c
        }
        if (pa.size != pb.size) return pa.size - pb.size
        return a.compareTo(b)
    }

    private fun compareFileNames(a: String, b: String): Int {
        val dotA = a.lastIndexOf('.').takeIf { it > 0 } ?: a.length
        val dotB = b.lastIndexOf('.').takeIf { it > 0 } ?: b.length
        val c = compareSegment(a.substring(0, dotA), b.substring(0, dotB))
        return if (c != 0) c else compareSegment(a.substring(dotA), b.substring(dotB))
    }

    fun compareSegment(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var ei = i
                while (ei < a.length && a[ei].isDigit()) ei++
                var ej = j
                while (ej < b.length && b[ej].isDigit()) ej++
                val na = a.substring(i, ei).trimStart('0')
                val nb = b.substring(j, ej).trimStart('0')
                if (na.length != nb.length) return na.length - nb.length
                val c = na.compareTo(nb)
                if (c != 0) return c
                i = ei
                j = ej
            } else {
                val c = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (c != 0) return c
                i++
                j++
            }
        }
        return (a.length - i) - (b.length - j)
    }
}
