package app.archivecompressor.android

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.os.Environment
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import app.archivecompressor.core.ArchiveType
import app.archivecompressor.core.CompressionSettings
import app.archivecompressor.core.OutputFormat
import app.archivecompressor.core.OutputOptions
import app.archivecompressor.core.Plan
import app.archivecompressor.core.PlanIO
import app.archivecompressor.core.Planner
import app.archivecompressor.core.Workspace
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Runs the real worker on a saved plan and checks the archive it writes to Downloads/Compressed (Android 9 path). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [28], application = app.archivecompressor.ui.TestApp::class)
class WorkerTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    private fun png(w: Int, h: Int, color: Int) = ByteArrayOutputStream().also {
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { Canvas(this).drawColor(color) }
            .compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    private fun runJob(options: OutputOptions): Pair<ListenableWorker.Result, File> {
        shadowOf(ctx as android.app.Application).grantPermissions(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        val input = File(ctx.cacheDir, "inputs/in-${System.nanoTime()}").apply { parentFile!!.mkdirs() }
        ZipOutputStream(input.outputStream()).use { z ->
            for (p in listOf(10, 2, 1)) {
                z.putNextEntry(ZipEntry("Ch 1/$p.png")); z.write(png(400, 600, 0xFF336699.toInt())); z.closeEntry()
            }
            z.putNextEntry(ZipEntry("ComicInfo.xml")); z.write("<x/>".toByteArray()); z.closeEntry()
        }
        val extract = File(ctx.cacheDir, "extract/x")
        val entries = runBlocking { Workspace.build(input, ArchiveType.ZIP, extract, AndroidBounds).use { it.entries } }
        val settings = CompressionSettings(OutputFormat.WEBP, 80, 2000)
        val planFile = File(ctx.cacheDir, "plans/p.plan").apply { parentFile!!.mkdirs() }
        PlanIO.write(Plan(ArchiveType.ZIP, input.absolutePath, extract.absolutePath, "My Comic.cbz", settings, options, Planner.items(entries, emptySet(), options)), planFile)

        val worker = TestListenableWorkerBuilder<CompressWorker>(ctx).setInputData(CompressWorker.input(planFile, 0, 0)).build()
        val result = runBlocking { worker.doWork() }
        assertFalse("input copy is deleted", input.exists())
        assertFalse("plan is deleted", planFile.exists())
        @Suppress("DEPRECATION")
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Compressed")
        val out = dir.listFiles()?.maxByOrNull { it.lastModified() }
            ?: throw AssertionError("No output in $dir; result: $result ${(result as? ListenableWorker.Result.Failure)?.outputData}")
        return result to out
    }

    @Test
    fun pagesJob() {
        val (result, out) = runJob(OutputOptions())
        assertTrue(result.toString(), result is ListenableWorker.Result.Success)
        assertTrue(out.name, out.name.startsWith("My Comic.compressed"))
        ZipFile(out).use { z ->
            assertEquals(listOf("Ch 1/0001.webp", "Ch 1/0002.webp", "Ch 1/0003.webp", "ComicInfo.xml"), z.entries().toList().map { it.name })
        }
        out.delete()
    }

    @Test
    fun stripJob() {
        val (result, out) = runJob(OutputOptions(strip = true, gap = 10))
        assertTrue(result.toString(), result is ListenableWorker.Result.Success)
        assertEquals(1, (result as ListenableWorker.Result.Success).outputData.getInt("strips", 0))
        ZipFile(out).use { z ->
            assertEquals(listOf("Ch 1/strip_001.webp", "ComicInfo.xml"), z.entries().toList().map { it.name })
            val bytes = z.getInputStream(z.getEntry("Ch 1/strip_001.webp")).readBytes()
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            assertEquals(400, o.outWidth)
            assertEquals(600 * 3 + 20, o.outHeight)
        }
        out.delete()
    }
}
