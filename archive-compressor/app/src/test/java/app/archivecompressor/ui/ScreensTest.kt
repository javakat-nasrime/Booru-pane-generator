package app.archivecompressor.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import app.archivecompressor.MainActivity
import app.archivecompressor.MainViewModel
import app.archivecompressor.UiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class TestApp : android.app.Application() {
    override fun onCreate() {
        super.onCreate()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            this,
            Configuration.Builder().setExecutor(SynchronousExecutor()).setTaskExecutor(SynchronousExecutor()).build(),
        )
    }
}

/**
 * Drives the real screens with a generated archive. Set -Dscreenshots.dir=/some/dir to save PNGs of each step.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi", application = TestApp::class)
class ScreensTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()
    private val activity get() = rule.activity

    private val shotDir = System.getProperty("screenshots.dir")?.let { File(it).apply { mkdirs() } }

    private fun page(label: String, w: Int, h: Int, color: Int): ByteArray {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(color)
        c.drawText(label, w * 0.1f, h * 0.5f, Paint().apply { textSize = w / 5f; this.color = Color.BLACK })
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun archive(): File {
        val f = File(activity.cacheDir, "Test Comic Vol 1.cbz")
        val colors = listOf(0xFFF4C7C3.toInt(), 0xFFC8E6C9.toInt(), 0xFFBBDEFB.toInt(), 0xFFFFF9C4.toInt())
        ZipOutputStream(f.outputStream()).use { z ->
            for (ch in listOf(1, 2, 10)) for (p in listOf(1, 2, 3, 10, 11)) {
                z.putNextEntry(ZipEntry("Chapter $ch/$p.png"))
                z.write(page("$ch-$p", 300, 450, colors[(ch + p) % colors.size]))
                z.closeEntry()
            }
            z.putNextEntry(ZipEntry("Chapter 1/credits.jpg.txt"))
            z.write("thanks".toByteArray())
            z.closeEntry()
            z.putNextEntry(ZipEntry("__MACOSX/._1.png"))
            z.write(ByteArray(4))
            z.closeEntry()
        }
        return f
    }

    /** Runs the main looper until [done], since work resumes on Main after background steps. */
    private fun await(what: String, vm: MainViewModel, timeoutMs: Long = 20_000, done: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!done()) {
            if (System.currentTimeMillis() > end) throw AssertionError("Timed out waiting for $what; state: ${vm.state.value}")
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        rule.waitForIdle()
    }

    private fun settle(ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        rule.waitForIdle()
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        val dir = shotDir ?: return
        val view = activity.window.decorView
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        activity.runOnUiThread { view.draw(Canvas(bmp)) }
        rule.waitForIdle()
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun reviewContentsAndStripFlow() {
        val vm = ViewModelProvider(activity)[MainViewModel::class.java]
        shot("1-home")
        activity.runOnUiThread { vm.open(Uri.fromFile(archive())) }
        await("review", vm) { vm.state.value is UiState.Review && !(vm.state.value as UiState.Review).estimating }
        val review = vm.state.value as UiState.Review
        assertEquals(16, review.entries.size)
        assertEquals(1, review.junkCount)
        assertEquals("Chapter 1/1.png", review.ordered.first().path)
        assertEquals("Chapter 10/11.png", review.ordered.filter { it.kind.isImage }.last().path)
        shot("2-review")

        rule.onNodeWithText("Contents").performClick()
        settle(2000) // thumbnails decode on IO threads
        shot("3-contents")

        activity.runOnUiThread { vm.bulk(app.archivecompressor.Bulk.ExcludeNonImages) }
        activity.runOnUiThread { vm.bulk(app.archivecompressor.Bulk.ExcludeFirstLast(0, 1)) }
        rule.waitForIdle()
        assertEquals(12, (vm.state.value as UiState.Review).summary.includedCount)
        shot("4-contents-excluded")

        rule.onNodeWithText("Done").performClick()
        rule.onNodeWithText("Long strip").performScrollTo().performClick()
        settle(500)
        val strip = vm.state.value as UiState.Review
        assertEquals(true, strip.options.strip)
        rule.onNodeWithText("Gap between pages").performScrollTo()
        shot("5-review-strip")
        println("STRIP INFO: ${strip.stripInfo}")
    }
}
