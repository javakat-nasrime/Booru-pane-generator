package com.appsweep

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

enum class CategoryFilter(val label: String) {
    ALL("All apps"),
    GAMES("Games"),
    GAMES_AND_UNCATEGORIZED("Games + uncategorized"),
    UNCATEGORIZED("Uncategorized"),
}

enum class SortOrder(val label: String) {
    SIZE("Size, largest first"),
    LAST_USED("Last used, oldest first"),
    NAME("Name"),
    INSTALLED("Install date, oldest first"),
}

enum class UnusedFilter(val label: String, val days: Int) {
    ANY("Any", 0),
    D30("Unused 30+ days", 30),
    D90("Unused 90+ days", 90),
    D180("Unused 180+ days", 180),
    D365("Unused 1+ year", 365),
}

enum class PaidFilter(val label: String) {
    ANY("Paid: any"),
    PAID_OR_IAP("Paid or in-app"),
    PAID_APP("Paid app"),
    NOT_PAID("Nothing spent"),
}

data class Filters(
    val category: CategoryFilter = CategoryFilter.GAMES_AND_UNCATEGORIZED,
    val unused: UnusedFilter = UnusedFilter.D90,
    val sort: SortOrder = SortOrder.SIZE,
    val paid: PaidFilter = PaidFilter.ANY,
    val hideSystem: Boolean = true,
    val query: String = "",
)

data class UiState(
    val loading: Boolean = true,
    val hasUsageAccess: Boolean = false,
    val usageDataSince: Long = 0,
    val filters: Filters = Filters(),
    val visible: List<AppEntry> = emptyList(),
    val selected: Set<String> = emptySet(),
    val selectedBytes: Long = 0,
    val visibleBytes: Long = 0,
    /** Imported purchase records; 0 means nothing imported yet. */
    val purchaseCount: Int = 0,
    val matchedPaidApps: Int = 0,
)

data class ImportResult(val records: Int, val matchedApps: Int, val error: String? = null)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val scanner = AppScanner(app)
    private val purchaseStore = PurchaseStore(app.filesDir.resolve("purchases.json"))
    private val purchases = MutableStateFlow<List<PurchaseRecord>>(emptyList())

    private val scan = MutableStateFlow<ScanResult?>(null)
    private val filters = MutableStateFlow(Filters())
    private val selected = MutableStateFlow<Set<String>>(emptySet())

    /** Packages waiting for the system uninstall dialog, in order. */
    private val uninstallQueue = ArrayDeque<String>()

    init {
        viewModelScope.launch {
            purchases.value = withContext(Dispatchers.IO) { purchaseStore.load() }
        }
    }

    val state: StateFlow<UiState> = combine(scan, filters, selected, purchases) { rawScan, f, sel, recs ->
        if (rawScan == null) return@combine UiState(loading = true, filters = f, purchaseCount = recs.size)
        val paid = PurchaseMatcher.match(recs, rawScan.apps)
        val result = rawScan.copy(apps = rawScan.apps.map { it.copy(paid = paid[it.packageName]) })
        val visible = applyFilters(result, f, recs.isNotEmpty())
        val byPkg = result.apps.associateBy { it.packageName }
        val liveSel = sel.filterTo(HashSet()) { it in byPkg }
        UiState(
            loading = false,
            hasUsageAccess = result.hasUsageAccess,
            usageDataSince = result.usageDataSince,
            filters = f,
            visible = visible,
            selected = liveSel,
            selectedBytes = liveSel.sumOf { byPkg.getValue(it).totalBytes },
            visibleBytes = visible.sumOf { it.totalBytes },
            purchaseCount = recs.size,
            matchedPaidApps = paid.size,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, UiState())

    fun refresh() {
        viewModelScope.launch {
            scan.value = withContext(Dispatchers.IO) { scanner.scan() }
        }
    }

    /** Imports a Takeout zip or the JSON files picked from one. */
    suspend fun importTakeout(uris: List<Uri>): ImportResult = withContext(Dispatchers.IO) {
        val resolver = getApplication<Application>().contentResolver
        try {
            val zipRecords = ArrayList<PurchaseRecord>()
            val jsonFiles = ArrayList<Pair<String, String>>()
            for (uri in uris) {
                val name = displayName(uri)
                val stream = resolver.openInputStream(uri) ?: continue
                stream.use {
                    if (name.lowercase().endsWith(".json")) {
                        jsonFiles += name to it.readBytes().toString(Charsets.UTF_8)
                    } else {
                        zipRecords += TakeoutParser.parseZip(it)
                    }
                }
            }
            // A JSON file picked directly counts even if it was renamed.
            val fromJson = if (jsonFiles.any { TakeoutParser.isPurchaseFile(it.first) }) {
                TakeoutParser.parseFiles(jsonFiles)
            } else {
                jsonFiles.flatMap { TakeoutParser.parseJson(it.second) }
            }
            val records = TakeoutParser.dedupe(zipRecords + fromJson)
            if (records.isEmpty()) {
                return@withContext ImportResult(0, 0, "No app purchases found. Pick the Takeout " +
                    "zip, or Purchase History.json from its \"Google Play Store\" folder.")
            }
            purchaseStore.save(records)
            purchases.value = records
            val apps = scan.value?.apps.orEmpty()
            ImportResult(records.size, PurchaseMatcher.match(records, apps).size)
        } catch (e: Exception) {
            ImportResult(0, 0, "Could not read the file: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun clearPurchases() {
        purchases.value = emptyList()
        viewModelScope.launch(Dispatchers.IO) { purchaseStore.clear() }
    }

    private fun displayName(uri: Uri): String {
        val resolver = getApplication<Application>().contentResolver
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { return it }
        }
        return uri.lastPathSegment.orEmpty()
    }

    fun setFilters(transform: (Filters) -> Filters) = filters.update(transform)

    fun toggle(pkg: String) = selected.update { if (pkg in it) it - pkg else it + pkg }

    fun selectAllVisible() = selected.update { it + state.value.visible.map(AppEntry::packageName) }

    fun clearSelection() = selected.update { emptySet() }

    /** Starts the uninstall queue; returns the first package to uninstall, if any. */
    fun startUninstall(): String? {
        uninstallQueue.clear()
        uninstallQueue.addAll(state.value.selected.sorted())
        return uninstallQueue.removeFirstOrNull()
    }

    /** Called when one uninstall dialog closes; returns the next package, or null when done. */
    fun nextUninstall(finished: String): String? {
        if (!scanner.isInstalled(finished)) selected.update { it - finished }
        val next = uninstallQueue.removeFirstOrNull()
        if (next == null) refresh()
        return next
    }

    fun adbScript(): String {
        val s = state.value
        val byPkg = scan.value?.apps?.associateBy { it.packageName } ?: emptyMap()
        return buildString {
            appendLine("# App Sweep: ${s.selected.size} apps, ${formatBytes(s.selectedBytes)}")
            appendLine("# Run from a PC with USB debugging enabled. Removes each app and its data.")
            s.selected.mapNotNull(byPkg::get).sortedByDescending { it.totalBytes }.forEach {
                appendLine("adb shell pm uninstall ${it.packageName}   # ${it.label}, ${formatBytes(it.totalBytes)}")
            }
        }
    }

    private fun applyFilters(result: ScanResult, f: Filters, havePurchases: Boolean): List<AppEntry> {
        val now = System.currentTimeMillis()
        val cutoff = now - TimeUnit.DAYS.toMillis(f.unused.days.toLong())
        val q = f.query.trim().lowercase()
        return result.apps.asSequence()
            .filter { !f.hideSystem || !it.isSystem }
            .filter {
                when (f.category) {
                    CategoryFilter.ALL -> true
                    CategoryFilter.GAMES -> it.isGame
                    CategoryFilter.GAMES_AND_UNCATEGORIZED -> it.isGame || it.isUncategorized
                    CategoryFilter.UNCATEGORIZED -> it.isUncategorized
                }
            }
            .filter {
                // Without usage access every app looks unused, so the filter is skipped.
                f.unused == UnusedFilter.ANY || !result.hasUsageAccess ||
                    (it.lastUsed < cutoff && it.firstInstallTime < cutoff)
            }
            .filter {
                // Without imported purchases every app looks unpaid, so the filter is skipped.
                !havePurchases || when (f.paid) {
                    PaidFilter.ANY -> true
                    PaidFilter.PAID_OR_IAP -> it.paid != null
                    PaidFilter.PAID_APP -> it.paid?.paidForApp == true
                    PaidFilter.NOT_PAID -> it.paid == null
                }
            }
            .filter { q.isEmpty() || it.label.lowercase().contains(q) || it.packageName.contains(q) }
            .sortedWith(
                when (f.sort) {
                    SortOrder.SIZE -> compareByDescending { it.totalBytes }
                    SortOrder.LAST_USED -> compareBy<AppEntry> { it.lastUsed }.thenBy { it.firstInstallTime }
                    SortOrder.NAME -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.label }
                    SortOrder.INSTALLED -> compareBy { it.firstInstallTime }
                }
            )
            .toList()
    }
}
