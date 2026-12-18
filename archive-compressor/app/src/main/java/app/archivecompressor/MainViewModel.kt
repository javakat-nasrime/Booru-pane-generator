package app.archivecompressor

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.archivecompressor.android.AndroidImageCodec
import app.archivecompressor.android.CompressWorker
import app.archivecompressor.android.CompressWorker.Companion as W
import app.archivecompressor.android.SettingsStore
import app.archivecompressor.android.Storage
import app.archivecompressor.core.ArchiveType
import app.archivecompressor.core.Archives
import app.archivecompressor.core.CompressionSettings
import app.archivecompressor.core.Preset
import app.archivecompressor.core.Progress
import app.archivecompressor.core.Report
import app.archivecompressor.core.Sample
import app.archivecompressor.core.ScanResult
import app.archivecompressor.core.Scanner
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
    data class Preparing(val name: String, val fraction: Float?) : UiState
    data class Review(
        val name: String,
        val scan: ScanResult,
        val preset: Preset,
        val custom: CompressionSettings,
        val estimate: Long?,
        val estimating: Boolean,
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

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val store = SettingsStore(app)
    private val wm = WorkManager.getInstance(app)
    private val codec = AndroidImageCodec()
    private val _state = MutableStateFlow<UiState>(UiState.Home)
    val state = _state.asStateFlow()

    private class Prepared(val file: File, val name: String, val type: ArchiveType)

    private var prepared: Prepared? = null
    private var samples: List<Sample>? = null
    private var prepareJob: Job? = null
    private var estimateJob: Job? = null
    private var watchJob: Job? = null

    init {
        // Reattach to a job that is still running after the app was closed.
        viewModelScope.launch {
            val running = wm.getWorkInfosForUniqueWorkFlow(W.WORK_NAME).first().firstOrNull { !it.state.isFinished }
            if (running != null && _state.value == UiState.Home) watch(running.id, running.progress.getString(W.KEY_NAME) ?: "")
        }
    }

    fun open(uri: Uri) {
        if (_state.value is UiState.Running) return
        prepareJob?.cancel()
        estimateJob?.cancel()
        prepareJob = viewModelScope.launch {
            val ctx = getApplication<Application>()
            val name = withContext(Dispatchers.IO) { Storage.displayName(ctx, uri) } ?: "archive"
            _state.value = UiState.Preparing(name, null)
            try {
                val dir = File(ctx.cacheDir, "inputs")
                val file = File(dir, UUID.randomUUID().toString())
                val scan = withContext(Dispatchers.IO) {
                    dir.deleteRecursively()
                    dir.mkdirs()
                    Storage.copy(ctx, uri, file) { f -> _state.value = UiState.Preparing(name, f) }
                    val type = Archives.detect(file)
                    prepared = Prepared(file, name, type)
                    Archives.open(file, type, tempDir()).use { Scanner.scan(it, type, file.length()) }
                }
                samples = null
                _state.value = UiState.Review(name, scan, store.preset, store.custom, null, scan.convertibleCount > 0)
                if (scan.convertibleCount > 0) estimate()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                discardInput()
                _state.value = UiState.Failed(e.message ?: "Couldn't read this archive.")
            }
        }
    }

    private fun tempDir() = File(getApplication<Application>().cacheDir, "scan")

    fun selectPreset(p: Preset) = updateReview { it.copy(preset = p) }

    /** Editing any advanced value switches to Custom, starting from the current preset's values. */
    fun updateCustom(change: (CompressionSettings) -> CompressionSettings) = updateReview { it.copy(preset = Preset.CUSTOM, custom = change(it.settings)) }

    private fun updateReview(change: (UiState.Review) -> UiState.Review) {
        val st = _state.value as? UiState.Review ?: return
        val next = change(st)
        store.preset = next.preset
        store.custom = next.custom
        _state.value = next
        if (next.settings != st.settings && next.scan.convertibleCount > 0) estimate(debounce = true)
    }

    private fun estimate(debounce: Boolean = false) {
        val p = prepared ?: return
        estimateJob?.cancel()
        estimateJob = viewModelScope.launch {
            if (debounce) delay(300)
            (_state.value as? UiState.Review)?.let { _state.value = it.copy(estimating = true) }
            try {
                val smp = samples ?: withContext(Dispatchers.IO) {
                    Archives.open(p.file, p.type, tempDir()).use { Scanner.samples(it) }
                }.also { samples = it }
                val st = _state.value as? UiState.Review ?: return@launch
                val est = withContext(Dispatchers.Default) { Scanner.estimate(st.scan, smp, codec, st.settings) }
                (_state.value as? UiState.Review)?.let { _state.value = it.copy(estimate = est, estimating = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                (_state.value as? UiState.Review)?.let { _state.value = it.copy(estimate = null, estimating = false) }
            }
        }
    }

    fun start() {
        val st = _state.value as? UiState.Review ?: return
        val p = prepared ?: return
        estimateJob?.cancel()
        val request = OneTimeWorkRequestBuilder<CompressWorker>()
            .setInputData(CompressWorker.input(p.file, p.name, p.type, st.settings))
            .build()
        wm.enqueueUniqueWork(W.WORK_NAME, ExistingWorkPolicy.KEEP, request)
        prepared = null // the worker owns and deletes the input copy now
        samples = null
        watch(request.id, p.name)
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
        prepared?.file?.delete()
        prepared = null
        samples = null
    }
}
