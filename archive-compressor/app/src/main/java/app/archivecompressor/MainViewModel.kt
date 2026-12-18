package app.archivecompressor

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.archivecompressor.android.AndroidBounds
import app.archivecompressor.android.AndroidImageCodec
import app.archivecompressor.android.CompressWorker
import app.archivecompressor.android.CompressWorker.Companion as W
import app.archivecompressor.android.SettingsStore
import app.archivecompressor.android.Storage
import app.archivecompressor.android.Thumbnails
import app.archivecompressor.core.ArchiveType
import app.archivecompressor.core.Archives
import app.archivecompressor.core.CompressionSettings
import app.archivecompressor.core.ImageKind
import app.archivecompressor.core.IndexedEntry
import app.archivecompressor.core.OutputOptions
import app.archivecompressor.core.Plan
import app.archivecompressor.core.PlanIO
import app.archivecompressor.core.Planner
import app.archivecompressor.core.Preset
import app.archivecompressor.core.Progress
import app.archivecompressor.core.Report
import app.archivecompressor.core.Sample
import app.archivecompressor.core.Scanner
import app.archivecompressor.core.StripLayout
import app.archivecompressor.core.Summary
import app.archivecompressor.core.Workspace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

sealed interface UiState {
    data object Home : UiState
    data class Preparing(val name: String, val label: String, val fraction: Float?) : UiState
    data class Review(
        val name: String,
        val type: ArchiveType,
        val archiveBytes: Long,
        /** Archive order. */
        val entries: List<IndexedEntry>,
        /** Current output order. */
        val ordered: List<IndexedEntry>,
        val excluded: Set<Int>,
        val junkCount: Int,
        val summary: Summary,
        val preset: Preset,
        val custom: CompressionSettings,
        val options: OutputOptions,
        val estimate: Long?,
        val estimating: Boolean,
        val stripInfo: String?,
        val showContents: Boolean = false,
        val canUndo: Boolean = false,
    ) : UiState {
        val settings get() = preset.settings ?: custom
    }
    data class Running(val name: String, val progress: Progress?) : UiState
    data class Done(
        val name: String,
        val outName: String,
        val location: String,
        val uri: Uri,
        val inSize: Long,
        val outSize: Long,
        val report: Report,
    ) : UiState
    data class Failed(val message: String) : UiState
}

/** One-tap clean-up actions in the contents browser. */
sealed interface Bulk {
    data object ExcludeNonImages : Bulk
    data object ExcludeAnimated : Bulk
    data class ExcludeFirstLast(val first: Int, val last: Int) : Bulk
    data class ExcludeSmallerThan(val kb: Int) : Bulk
    data class SetIncluded(val ids: Collection<Int>, val include: Boolean) : Bulk
    data object IncludeAll : Bulk
    data object Invert : Bulk
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val store = SettingsStore(app)
    private val wm = WorkManager.getInstance(app)
    private val codec = AndroidImageCodec()
    private val thumbs = Thumbnails()
    private val _state = MutableStateFlow<UiState>(UiState.Home)
    val state = _state.asStateFlow()

    private var workspace: Workspace? = null
    private var inputFile: File? = null
    private var extractDir: File? = null
    private var samples: List<Sample>? = null
    private val undoStack = ArrayDeque<Set<Int>>()
    private var prepareJob: Job? = null
    private var estimateJob: Job? = null
    private var watchJob: Job? = null

    init {
        // Reattach to a job that is still running after the app was closed.
        viewModelScope.launch {
            val running = runningWork()
            if (running != null && _state.value == UiState.Home) watch(running.id, running.progress.getString(W.KEY_NAME) ?: "")
        }
    }

    private suspend fun runningWork() = wm.getWorkInfosForUniqueWorkFlow(W.WORK_NAME).first().firstOrNull { !it.state.isFinished }

    fun open(uri: Uri) {
        if (_state.value is UiState.Running) return
        prepareJob?.cancel()
        estimateJob?.cancel()
        prepareJob = viewModelScope.launch {
            val ctx = getApplication<Application>()
            val name = withContext(Dispatchers.IO) { Storage.displayName(ctx, uri) } ?: "archive"
            runningWork()?.let {
                watch(it.id, it.progress.getString(W.KEY_NAME) ?: name)
                return@launch
            }
            discardInput()
            _state.value = UiState.Preparing(name, "Copying archive…", null)
            try {
                val id = UUID.randomUUID().toString()
                val file = File(ctx.cacheDir, "inputs/$id")
                val extract = File(ctx.cacheDir, "extract/$id")
                val ws = withContext(Dispatchers.IO) {
                    // Leftovers from earlier sessions; no job is running, so nothing here is in use.
                    listOf("inputs", "extract", "plans").forEach { File(ctx.cacheDir, it).deleteRecursively() }
                    file.parentFile!!.mkdirs()
                    inputFile = file
                    extractDir = extract
                    Storage.copy(ctx, uri, file) { f -> _state.value = UiState.Preparing(name, "Copying archive…", f) }
                    val type = Archives.detect(file)
                    val verb = if (type == ArchiveType.ZIP) "Reading" else "Unpacking"
                    var last = 0L
                    Workspace.build(file, type, extract, AndroidBounds) { done, total ->
                        val now = System.currentTimeMillis()
                        if (now - last > 100 || done == total) {
                            last = now
                            _state.value = UiState.Preparing(name, "$verb files: $done of $total", done.toFloat() / maxOf(1, total))
                        }
                    }
                }
                workspace = ws
                samples = null
                undoStack.clear()
                val options = store.options
                val base = UiState.Review(
                    name = name, type = ws.type, archiveBytes = file.length(), entries = ws.entries,
                    ordered = Planner.order(ws.entries, options.order), excluded = emptySet(), junkCount = ws.junkCount,
                    summary = Scanner.summarize(ws.type, file.length(), ws.entries, emptySet(), ws.junkCount),
                    preset = store.preset, custom = store.custom, options = options,
                    estimate = null, estimating = false, stripInfo = null,
                )
                val review = withDerived(base, base)
                _state.value = review.copy(estimating = review.summary.convertibleCount > 0)
                if (review.summary.convertibleCount > 0) estimate()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                discardInput()
                _state.value = UiState.Failed(e.message ?: "Couldn't read this archive.")
            }
        }
    }

    // --- Review settings ---------------------------------------------------------------------

    fun selectPreset(p: Preset) = updateReview { it.copy(preset = p) }

    /** Editing any advanced value switches to Custom, starting from the current preset's values. */
    fun updateCustom(change: (CompressionSettings) -> CompressionSettings) =
        updateReview { it.copy(preset = Preset.CUSTOM, custom = change(it.settings)) }

    fun updateOptions(change: (OutputOptions) -> OutputOptions) = updateReview { it.copy(options = change(it.options)) }

    fun showContents(show: Boolean) {
        (_state.value as? UiState.Review)?.let { _state.value = it.copy(showContents = show) }
    }

    private fun updateReview(change: (UiState.Review) -> UiState.Review) {
        val st = _state.value as? UiState.Review ?: return
        val next = withDerived(st, change(st))
        store.preset = next.preset
        store.custom = next.custom
        store.options = next.options
        _state.value = next
        val estimateInputs = { r: UiState.Review -> Triple(r.settings, r.excluded, r.summary.convertibleCount) }
        if (estimateInputs(next) != estimateInputs(st) && next.summary.convertibleCount > 0) estimate(debounce = true)
    }

    /** Recomputes the order, totals and strip preview that depend on the user's choices. */
    private fun withDerived(old: UiState.Review, new: UiState.Review): UiState.Review {
        val ordered = if (old.options.order == new.options.order && old !== new) new.ordered else Planner.order(new.entries, new.options.order)
        val summary = if (old.excluded == new.excluded && old !== new) new.summary
        else Scanner.summarize(new.type, new.archiveBytes, new.entries, new.excluded, new.junkCount)
        return new.copy(ordered = ordered, summary = summary, stripInfo = stripInfo(new), canUndo = undoStack.isNotEmpty())
    }

    private fun stripInfo(r: UiState.Review): String? {
        if (!r.options.strip) return null
        val items = Planner.items(r.entries, r.excluded, r.options)
        val maxMemory = Runtime.getRuntime().maxMemory()
        val pieces = StripLayout.layout(items, r.options, r.settings) { w -> StripLayout.maxHeight(r.settings.format, w, maxMemory) }
        if (pieces.isEmpty()) return "No pages to stitch."
        val pages = items.count(StripLayout::stitchable)
        val folders = pieces.map { it.outPath.substringBeforeLast('/', "") }.distinct().size
        val widths = pieces.map { it.width }.distinct()
        val widthText = if (widths.size == 1) "${widths[0]} px wide" else "${widths.min()}–${widths.max()} px wide"
        val folderText = if (r.options.split == app.archivecompressor.core.StripSplit.PER_FOLDER && folders > 1) "$folders folders, " else ""
        val copied = items.size - pages
        val copiedText = if (copied > 0) " $copied other files are copied as they are." else ""
        return "$pages pages → ${folderText}${pieces.size} strip images, $widthText.$copiedText"
    }

    private fun estimate(debounce: Boolean = false) {
        val ws = workspace ?: return
        estimateJob?.cancel()
        estimateJob = viewModelScope.launch {
            if (debounce) delay(300)
            (_state.value as? UiState.Review)?.let { _state.value = it.copy(estimating = true) }
            try {
                val smp = samples ?: withContext(Dispatchers.IO) { Scanner.samples(ws.entries, ws) }.also { samples = it }
                val st = _state.value as? UiState.Review ?: return@launch
                val est = withContext(Dispatchers.Default) { Scanner.estimate(st.summary, smp, codec, st.settings) }
                (_state.value as? UiState.Review)?.let { _state.value = it.copy(estimate = est, estimating = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                (_state.value as? UiState.Review)?.let { _state.value = it.copy(estimate = null, estimating = false) }
            }
        }
    }

    // --- Contents: include / exclude ---------------------------------------------------------

    fun toggle(id: Int) {
        val st = _state.value as? UiState.Review ?: return
        setExcluded(if (id in st.excluded) st.excluded - id else st.excluded + id, undoable = false)
    }

    /** Applies a bulk action and returns how many files changed state. */
    fun bulk(action: Bulk): Int {
        val st = _state.value as? UiState.Review ?: return 0
        val ex = st.excluded
        val next: Set<Int> = when (action) {
            Bulk.ExcludeNonImages -> ex + st.entries.filter { !it.kind.isImage }.map { it.id }
            Bulk.ExcludeAnimated -> ex + st.entries.filter { it.kind == ImageKind.GIF || it.kind == ImageKind.ANIMATED_WEBP }.map { it.id }
            is Bulk.ExcludeFirstLast -> ex + st.ordered.filter { it.kind.isImage }.groupBy { it.folder }.values.flatMap { pages ->
                pages.take(action.first) + pages.takeLast(action.last)
            }.map { it.id }
            is Bulk.ExcludeSmallerThan -> ex + st.entries.filter { it.size < action.kb * 1024L }.map { it.id }
            is Bulk.SetIncluded -> if (action.include) ex - action.ids.toSet() else ex + action.ids
            Bulk.IncludeAll -> emptySet()
            Bulk.Invert -> st.entries.map { it.id }.toSet() - ex
        }
        val changed = (next - ex).size + (ex - next).size
        if (changed > 0) setExcluded(next, undoable = true)
        return changed
    }

    fun undo() {
        val prev = undoStack.removeLastOrNull() ?: return
        setExcluded(prev, undoable = false)
    }

    private fun setExcluded(next: Set<Int>, undoable: Boolean) {
        val st = _state.value as? UiState.Review ?: return
        if (undoable) {
            undoStack.addLast(st.excluded)
            while (undoStack.size > 20) undoStack.removeFirst()
        }
        updateReview { it.copy(excluded = next) }
    }

    suspend fun thumbnail(e: IndexedEntry, px: Int): Bitmap? = workspace?.let { thumbs.thumbnail(it, e, px) }

    suspend fun fullImage(e: IndexedEntry, screenWidth: Int): Bitmap? = workspace?.let { thumbs.full(it, e, screenWidth) }

    // --- Running ---------------------------------------------------------------------------

    fun start() {
        val st = _state.value as? UiState.Review ?: return
        val ws = workspace ?: return
        val file = inputFile ?: return
        val extract = extractDir ?: return
        estimateJob?.cancel()
        val ctx = getApplication<Application>()
        val planFile = File(ctx.cacheDir, "plans/${UUID.randomUUID()}.plan").apply { parentFile?.mkdirs() }
        PlanIO.write(
            Plan(
                type = ws.type, inputPath = file.absolutePath, extractDir = extract.absolutePath, name = st.name,
                settings = st.settings, options = st.options, items = Planner.items(st.entries, st.excluded, st.options),
            ),
            planFile,
        )
        val request = OneTimeWorkRequestBuilder<CompressWorker>()
            .setInputData(CompressWorker.input(planFile, st.junkCount, st.excluded.size))
            .build()
        // The worker now owns the input copy, the unpacked files and the plan, and deletes them when done.
        ws.close()
        workspace = null
        inputFile = null
        extractDir = null
        samples = null
        thumbs.clear()
        wm.enqueueUniqueWork(W.WORK_NAME, ExistingWorkPolicy.KEEP, request)
        watch(request.id, st.name)
    }

    fun cancelRunning() {
        wm.cancelUniqueWork(W.WORK_NAME)
    }

    private fun watch(id: UUID, name: String) {
        _state.value = UiState.Running(name, null)
        watchJob?.cancel()
        watchJob = viewModelScope.launch {
            wm.getWorkInfoByIdFlow(id).filterNotNull()
                .onEach { info -> _state.value = toState(info, name) }
                .first { it.state.isFinished }
        }
    }

    private fun toState(info: WorkInfo, fallbackName: String): UiState {
        val d = info.outputData
        return when (info.state) {
            WorkInfo.State.SUCCEEDED -> UiState.Done(
                name = d.getString(W.KEY_NAME) ?: fallbackName,
                outName = d.getString(W.KEY_OUT_NAME) ?: "",
                location = d.getString(W.KEY_OUT_LOCATION) ?: "",
                uri = Uri.parse(d.getString(W.KEY_OUT_URI)),
                inSize = d.getLong(W.KEY_IN_SIZE, 0),
                outSize = d.getLong(W.KEY_OUT_SIZE, 0),
                report = Report(
                    converted = d.getInt("converted", 0), keptNotSmaller = d.getInt("kept", 0),
                    copiedAnimated = d.getInt("animated", 0), copiedOther = d.getInt("other", 0),
                    failed = d.getInt("failed", 0), junkRemoved = d.getInt("junk", 0),
                    excluded = d.getInt("excluded", 0), strips = d.getInt("strips", 0),
                ),
            )
            WorkInfo.State.FAILED -> UiState.Failed(d.getString(W.KEY_ERROR) ?: "Compression failed.")
            WorkInfo.State.CANCELLED -> UiState.Home
            else -> {
                val p = info.progress
                val name = p.getString(W.KEY_NAME) ?: fallbackName
                if (p.getInt(W.KEY_TOTAL, 0) == 0) UiState.Running(name, null)
                else UiState.Running(
                    name,
                    Progress(
                        p.getInt(W.KEY_DONE, 0), p.getInt(W.KEY_TOTAL, 0),
                        p.getLong(W.KEY_BYTES_IN, 0), p.getLong(W.KEY_BYTES_OUT, 0), p.getString(W.KEY_CURRENT) ?: "",
                    ),
                )
            }
        }
    }

    fun reset() {
        prepareJob?.cancel()
        estimateJob?.cancel()
        discardInput()
        _state.value = UiState.Home
    }

    private fun discardInput() {
        workspace?.close()
        workspace = null
        val file = inputFile
        val extract = extractDir
        inputFile = null
        extractDir = null
        samples = null
        undoStack.clear()
        thumbs.clear()
        viewModelScope.launch(Dispatchers.IO) {
            file?.delete()
            extract?.deleteRecursively()
        }
    }

    override fun onCleared() {
        workspace?.close()
    }
}
