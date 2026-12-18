package app.archivecompressor.android

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.archivecompressor.MainActivity
import app.archivecompressor.R
import app.archivecompressor.core.Archives
import app.archivecompressor.core.ArchiveType
import app.archivecompressor.core.CompressionPipeline
import app.archivecompressor.core.CompressionSettings
import app.archivecompressor.core.OutputFormat
import app.archivecompressor.core.Report
import app.archivecompressor.core.formatBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class CompressWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val input = File(inputData.getString(KEY_INPUT) ?: return Result.failure())
        val name = inputData.getString(KEY_NAME) ?: input.name
        val type = ArchiveType.valueOf(inputData.getString(KEY_TYPE)!!)
        val settings = CompressionSettings(
            format = OutputFormat.valueOf(inputData.getString(KEY_FORMAT)!!),
            quality = inputData.getInt(KEY_QUALITY, 80),
            maxShortEdge = inputData.getInt(KEY_MAX_EDGE, 0),
        )
        val workDir = File(applicationContext.cacheDir, "work/$id")
        val outTmp = File(applicationContext.cacheDir, "out/$id.zip").apply { parentFile?.mkdirs() }
        createChannels()
        try {
            setForeground(foregroundInfo(name, 0, 0))
        } catch (e: Exception) {
            // Foreground start can be refused when the app is in the background; the work still runs.
        }

        return try {
            val inputSize = input.length()
            // Each parallel decode can hold a full-size bitmap; stay sequential on small heaps.
            val parallelism = if (Runtime.getRuntime().maxMemory() >= 384L shl 20) 2 else 1
            val pipeline = CompressionPipeline(AndroidImageCodec(), settings, workDir, parallelism)
            var lastUpdate = 0L
            val report: Report = withContext(Dispatchers.IO) {
                Archives.open(input, type, workDir).use { src ->
                    outTmp.outputStream().buffered(256 * 1024).use { out ->
                        pipeline.run(src, out) { p ->
                            val now = System.currentTimeMillis()
                            if (now - lastUpdate > 300 || p.done == p.total) {
                                lastUpdate = now
                                setProgress(
                                    workDataOf(
                                        KEY_NAME to name, KEY_DONE to p.done, KEY_TOTAL to p.total,
                                        KEY_BYTES_IN to p.bytesIn, KEY_BYTES_OUT to p.bytesOut, KEY_CURRENT to p.current,
                                    ),
                                )
                                notifyProgress(name, p.done, p.total)
                            }
                        }
                    }
                }
            }
            val outName = Storage.outputName(name)
            val outSize = outTmp.length()
            val saved = withContext(Dispatchers.IO) { Storage.saveOutput(applicationContext, outTmp, outName) }
            notifyDone(name, "${formatBytes(inputSize)} → ${formatBytes(outSize)}")
            Result.success(
                workDataOf(
                    KEY_NAME to name, KEY_OUT_URI to saved.uri.toString(), KEY_OUT_LOCATION to saved.location,
                    KEY_OUT_NAME to outName, KEY_IN_SIZE to inputSize, KEY_OUT_SIZE to outSize,
                    "converted" to report.converted, "kept" to report.keptNotSmaller,
                    "animated" to report.copiedAnimated, "other" to report.copiedOther,
                    "failed" to report.failed, "junk" to report.junkRemoved,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val msg = when (e) {
                is OutOfMemoryError -> "Ran out of memory. Try the Smallest preset or a smaller maximum size."
                else -> e.message ?: e.javaClass.simpleName
            }
            notifyDone(name, "Failed: $msg")
            Result.failure(workDataOf(KEY_NAME to name, KEY_ERROR to msg))
        } finally {
            workDir.deleteRecursively()
            outTmp.delete()
            input.delete()
        }
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL_PROGRESS, "Compression progress", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CHANNEL_DONE, "Finished compressions", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun openAppIntent() = PendingIntent.getActivity(
        applicationContext, 0,
        Intent(applicationContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun progressNotification(name: String, done: Int, total: Int) =
        NotificationCompat.Builder(applicationContext, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat_compress)
            .setContentTitle("Compressing $name")
            .setContentText(if (total > 0) "$done of $total files" else "Starting…")
            .setProgress(total, done, total == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent())
            .addAction(0, "Cancel", WorkManager.getInstance(applicationContext).createCancelPendingIntent(id))
            .build()

    private fun foregroundInfo(name: String, done: Int, total: Int): ForegroundInfo {
        val n = progressNotification(name, done, total)
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(NOTIFICATION_PROGRESS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(NOTIFICATION_PROGRESS, n)
    }

    private fun canNotify() = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    @android.annotation.SuppressLint("MissingPermission")
    private fun notifyProgress(name: String, done: Int, total: Int) {
        if (canNotify()) NotificationManagerCompat.from(applicationContext).notify(NOTIFICATION_PROGRESS, progressNotification(name, done, total))
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun notifyDone(name: String, text: String) {
        if (!canNotify()) return
        val n = NotificationCompat.Builder(applicationContext, CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_stat_compress)
            .setContentTitle(name)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
        NotificationManagerCompat.from(applicationContext).notify(NOTIFICATION_DONE, n)
    }

    companion object {
        const val WORK_NAME = "compress"
        const val KEY_INPUT = "input"
        const val KEY_NAME = "name"
        const val KEY_TYPE = "type"
        const val KEY_FORMAT = "format"
        const val KEY_QUALITY = "quality"
        const val KEY_MAX_EDGE = "maxEdge"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_BYTES_IN = "bytesIn"
        const val KEY_BYTES_OUT = "bytesOut"
        const val KEY_CURRENT = "current"
        const val KEY_OUT_URI = "outUri"
        const val KEY_OUT_NAME = "outName"
        const val KEY_OUT_LOCATION = "outLocation"
        const val KEY_IN_SIZE = "inSize"
        const val KEY_OUT_SIZE = "outSize"
        const val KEY_ERROR = "error"
        private const val CHANNEL_PROGRESS = "progress"
        private const val CHANNEL_DONE = "done"
        private const val NOTIFICATION_PROGRESS = 1
        private const val NOTIFICATION_DONE = 2

        fun input(file: File, name: String, type: ArchiveType, s: CompressionSettings): Data = workDataOf(
            KEY_INPUT to file.absolutePath, KEY_NAME to name, KEY_TYPE to type.name,
            KEY_FORMAT to s.format.name, KEY_QUALITY to s.quality, KEY_MAX_EDGE to s.maxShortEdge,
        )
    }
}
