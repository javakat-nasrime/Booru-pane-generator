package com.appsweep

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.InputStream
import java.text.Normalizer
import java.util.zip.ZipInputStream

/**
 * One purchase from a Google Takeout "Google Play Store" export.
 *
 * Google documents the purchase fields (`doc` with `title` and `documentType`, `invoicePrice`,
 * `purchaseTime`) but not the exact file layout, so the parser walks the JSON for any object
 * holding a `doc` rather than relying on fixed paths.
 */
data class PurchaseRecord(
    val kind: Kind,
    val title: String,
    /** Package name, when the export carries one. */
    val packageName: String?,
    val price: String?,
    val time: String?,
) {
    enum class Kind { APP, IN_APP, UNKNOWN }
}

/** What was bought for one installed app. */
data class PaidInfo(
    val appPrice: String?,
    val inAppCount: Int,
) {
    val paidForApp: Boolean get() = appPrice != null
}

object TakeoutParser {
    private val PACKAGE_RE = Regex("^[a-zA-Z][\\w]*(\\.[a-zA-Z_][\\w]*)+$")
    private val PRICE_KEYS = listOf("invoicePrice", "totalPrice", "price", "amount")
    private val TIME_KEYS = listOf("purchaseTime", "creationTime", "orderTime", "acquisitionTime")
    private val ID_KEYS = listOf("packageName", "docid", "docId", "backendDocid", "documentId", "id")

    /** Only purchase and order files; library and install history list free apps too. */
    fun isPurchaseFile(name: String): Boolean {
        val n = name.substringAfterLast('/').lowercase()
        return n.endsWith(".json") && ("purchase" in n || "order" in n)
    }

    /** Reads a Takeout zip, parsing the purchase/order JSON files inside it. */
    fun parseZip(input: InputStream): List<PurchaseRecord> {
        val files = ArrayList<Pair<String, String>>()
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.isDirectory && isPurchaseFile(entry.name)) {
                    files += entry.name to zip.readBytes().toString(Charsets.UTF_8)
                }
            }
        }
        return parseFiles(files)
    }

    /**
     * Parses (file name, JSON text) pairs. Purchase history and order history describe the
     * same purchases in different formats, so order files are used only when the purchase
     * files yield nothing; otherwise in-app items would be counted twice.
     */
    fun parseFiles(files: List<Pair<String, String>>): List<PurchaseRecord> {
        val relevant = files.filter { isPurchaseFile(it.first) }
        val (purchase, order) = relevant.partition { "purchase" in it.first.substringAfterLast('/').lowercase() }
        val fromPurchase = purchase.flatMap { parseJson(it.second) }
        return dedupe(fromPurchase.ifEmpty { order.flatMap { parseJson(it.second) } })
    }

    fun parseJson(text: String): List<PurchaseRecord> {
        val root = try {
            JSONTokener(text).nextValue()
        } catch (_: Exception) {
            return emptyList()
        }
        val out = ArrayList<PurchaseRecord>()
        walk(root, inheritedPrice = null, inheritedTime = null, out = out)
        return dedupe(out)
    }

    fun dedupe(records: List<PurchaseRecord>): List<PurchaseRecord> =
        records.distinctBy { listOf(it.kind, it.title, it.packageName, it.price, it.time) }

    private fun walk(node: Any?, inheritedPrice: String?, inheritedTime: String?, out: MutableList<PurchaseRecord>) {
        when (node) {
            is JSONArray -> for (i in 0 until node.length()) {
                walk(node.opt(i), inheritedPrice, inheritedTime, out)
            }
            is JSONObject -> {
                val price = firstString(node, PRICE_KEYS) ?: inheritedPrice
                val time = firstString(node, TIME_KEYS) ?: inheritedTime
                val doc = node.optJSONObject("doc")
                if (doc != null) {
                    record(doc, price, time)?.let(out::add)
                }
                for (key in node.keys()) {
                    if (key != "doc") walk(node.opt(key), price, time, out)
                }
            }
        }
    }

    private fun record(doc: JSONObject, price: String?, time: String?): PurchaseRecord? {
        val title = doc.optString("title").trim()
        if (title.isEmpty()) return null
        if (price != null && isZeroPrice(price)) return null
        val kind = kindOf(doc.optString("documentType"))
        if (kind == null) return null // books, movies, music
        val pkg = ID_KEYS.asSequence()
            .map { doc.optString(it) }
            .firstOrNull { it.isNotEmpty() && PACKAGE_RE.matches(it) }
        return PurchaseRecord(kind, title, pkg, price, time)
    }

    /** Null for content that is not an app (books, movies, music). */
    internal fun kindOf(documentType: String): PurchaseRecord.Kind? {
        val t = documentType.lowercase().replace('-', ' ').replace('_', ' ')
        return when {
            t.isBlank() -> PurchaseRecord.Kind.UNKNOWN
            "in app" in t || "inapp" in t || "subscription" in t -> PurchaseRecord.Kind.IN_APP
            "app" in t || "game" in t -> PurchaseRecord.Kind.APP
            else -> null
        }
    }

    internal fun isZeroPrice(price: String): Boolean {
        val digits = price.filter(Char::isDigit)
        return digits.isNotEmpty() && digits.all { it == '0' }
    }

    private fun firstString(o: JSONObject, keys: List<String>): String? {
        for (k in keys) {
            val v = o.opt(k)
            if (v is String && v.isNotBlank()) return v
            // Some exports nest money as { "amount": ..., "currency": ... }.
            if (v is JSONObject) {
                val amount = v.opt("amount") ?: v.opt("value") ?: v.opt("units")
                if (amount != null) return listOfNotNull(v.optString("currency").ifEmpty { null }, amount.toString()).joinToString(" ")
            }
        }
        return null
    }
}

object PurchaseMatcher {
    /**
     * Maps installed package names to what was bought for them.
     * Matches by package name when the record has one, otherwise by title:
     * - app purchases: the Play title, ignoring a subtitle after ":" / " - ", equals the app label;
     * - in-app items: Play titles them "Item (App name)", so the last parenthesized part is matched.
     */
    fun match(records: List<PurchaseRecord>, apps: List<AppEntry>): Map<String, PaidInfo> {
        val byPkg = apps.associateBy { it.packageName }
        val byLabel = apps.groupBy { normalize(it.label) }

        val appPrice = HashMap<String, String>()
        val inApp = HashMap<String, Int>()

        for (r in records) {
            val targets: List<String> = when {
                r.packageName != null && r.packageName in byPkg -> listOf(r.packageName)
                r.packageName != null -> emptyList()
                else -> candidateTitles(r).flatMap { byLabel[it].orEmpty() }.map { it.packageName }.distinct()
            }
            for (pkg in targets) {
                val isInApp = r.kind == PurchaseRecord.Kind.IN_APP ||
                    (r.kind == PurchaseRecord.Kind.UNKNOWN && parenthesized(r.title) != null)
                if (isInApp) {
                    inApp[pkg] = (inApp[pkg] ?: 0) + 1
                } else {
                    appPrice.putIfAbsent(pkg, r.price ?: "paid")
                }
            }
        }
        return (appPrice.keys + inApp.keys).associateWith {
            PaidInfo(appPrice[it], inApp[it] ?: 0)
        }
    }

    private fun candidateTitles(r: PurchaseRecord): List<String> {
        val inner = parenthesized(r.title)
        val forApp = listOf(r.title, stripSubtitle(r.title))
        val raw = when (r.kind) {
            PurchaseRecord.Kind.IN_APP -> listOfNotNull(inner, inner?.let(::stripSubtitle))
            PurchaseRecord.Kind.APP -> forApp
            PurchaseRecord.Kind.UNKNOWN -> forApp + listOfNotNull(inner)
        }
        return raw.map(::normalize).filter { it.length >= 2 }.distinct()
    }

    internal fun parenthesized(title: String): String? {
        val t = title.trim()
        if (!t.endsWith(")")) return null
        val open = t.lastIndexOf('(')
        if (open <= 0) return null
        return t.substring(open + 1, t.length - 1).trim().ifEmpty { null }
    }

    internal fun stripSubtitle(title: String): String {
        val cut = listOf(":", " - ", " – ", " — ", " | ")
            .map { title.indexOf(it) }
            .filter { it > 0 }
            .minOrNull() ?: return title
        return title.substring(0, cut)
    }

    /** Lowercase letters and digits only, without accents or ™/® marks. */
    internal fun normalize(s: String): String =
        Normalizer.normalize(s.replace(Regex("[™®©℠]"), ""), Normalizer.Form.NFKD)
            .lowercase()
            .filter(Char::isLetterOrDigit)
}

/** Keeps imported purchase records in app storage so they survive restarts. */
class PurchaseStore(private val file: File) {
    fun load(): List<PurchaseRecord> {
        if (!file.exists()) return emptyList()
        return try {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                PurchaseRecord(
                    kind = PurchaseRecord.Kind.valueOf(o.getString("kind")),
                    title = o.getString("title"),
                    packageName = o.optString("packageName").ifEmpty { null },
                    price = o.optString("price").ifEmpty { null },
                    time = o.optString("time").ifEmpty { null },
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun save(records: List<PurchaseRecord>) {
        val arr = JSONArray()
        records.forEach { r ->
            arr.put(JSONObject().apply {
                put("kind", r.kind.name)
                put("title", r.title)
                r.packageName?.let { put("packageName", it) }
                r.price?.let { put("price", it) }
                r.time?.let { put("time", it) }
            })
        }
        file.writeText(arr.toString())
    }

    fun clear() {
        file.delete()
    }
}
