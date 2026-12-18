package app.archivecompressor.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import app.archivecompressor.core.CompressionSettings
import app.archivecompressor.core.ImageKind
import app.archivecompressor.core.ImageSniffer
import app.archivecompressor.core.OutputFormat
import app.archivecompressor.core.OutputOptions
import app.archivecompressor.core.PlanItem
import app.archivecompressor.core.StripLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

/** Runs the real Android decode / draw / encode code through Robolectric's native graphics. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class AndroidGraphicsTest {

    private fun png(w: Int, h: Int, color: Int, alpha: Boolean = false): ByteArray {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(b).drawColor(color)
        if (alpha) b.setPixel(0, 0, Color.TRANSPARENT)
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun decode(bytes: ByteArray) = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)!!

    @Test
    fun transcodesToWebpAndDownscales() {
        val src = png(1000, 3000, Color.RED)
        val enc = AndroidImageCodec().transcode(src, ImageKind.PNG, CompressionSettings(OutputFormat.WEBP, 80, 500))
        assertNotNull(enc)
        assertEquals(ImageKind.WEBP, ImageSniffer.sniff(enc!!.bytes))
        val out = decode(enc.bytes)
        assertEquals(500, out.width)
        assertEquals(1500, out.height)
    }

    @Test
    fun jpegFlattensTransparencyOnWhite() {
        val enc = AndroidImageCodec().transcode(png(64, 64, Color.TRANSPARENT, alpha = true), ImageKind.PNG, CompressionSettings(OutputFormat.JPEG, 90, 0))!!
        assertEquals(ImageKind.JPEG, ImageSniffer.sniff(enc.bytes))
        val px = decode(enc.bytes).getPixel(32, 32)
        assertTrue("expected white, got ${Integer.toHexString(px)}", Color.red(px) > 240 && Color.green(px) > 240 && Color.blue(px) > 240)
    }

    @Test
    fun boundsReader() {
        assertEquals(320 to 200, AndroidBounds.read(png(320, 200, Color.BLUE).inputStream()))
    }

    @Test
    fun regionDecodeReturnsRequestedRows() {
        val bytes = png(100, 400, Color.GREEN)
        val part = RegionDecode.decode(bytes, 100, 100, 300, 100, 200)!!
        assertEquals(100, part.width)
        assertEquals(200, part.height)
    }

    @Test
    fun rendersStripPieceWithScaledPagesAndGap() {
        val pages = mapOf(
            0 to png(400, 600, Color.RED),
            1 to png(800, 1200, Color.BLUE), // scaled down to 400 x 600
        )
        val items = pages.map { (id, b) -> PlanItem(id, "c/$id.png", b.size.toLong(), ImageKind.PNG, decode(b).width, decode(b).height) }
        val settings = CompressionSettings(OutputFormat.WEBP, 90, 0)
        val piece = StripLayout.layout(items, OutputOptions(strip = true, gap = 20), settings) { 16000 }.single()
        assertEquals(400 to 1220, piece.width to piece.height)

        val rendered = AndroidStripRenderer().render(piece, { id -> pages.getValue(id).inputStream() }, Color.BLACK, settings)!!
        assertEquals(0, rendered.failedPages)
        assertEquals(OutputFormat.WEBP, rendered.encoded.format)
        val out = decode(rendered.encoded.bytes)
        assertEquals(400, out.width)
        assertEquals(1220, out.height)
        fun near(px: Int, r: Int, g: Int, b: Int) = Math.abs(Color.red(px) - r) < 40 && Math.abs(Color.green(px) - g) < 40 && Math.abs(Color.blue(px) - b) < 40
        assertTrue(near(out.getPixel(200, 300), 255, 0, 0))   // first page
        assertTrue(near(out.getPixel(200, 610), 0, 0, 0))     // gap
        assertTrue(near(out.getPixel(200, 900), 0, 0, 255))   // second page
    }

    @Test
    fun tallStripFallsBackToJpeg() {
        val page = png(100, 17000, Color.WHITE)
        val item = PlanItem(0, "p.png", page.size.toLong(), ImageKind.PNG, 100, 17000)
        val settings = CompressionSettings(OutputFormat.WEBP, 80, 0)
        val piece = StripLayout.layout(listOf(item), OutputOptions(strip = true), settings) { 20000 }.single()
        val rendered = AndroidStripRenderer().render(piece, { page.inputStream() }, Color.WHITE, settings)!!
        assertEquals(OutputFormat.JPEG, rendered.encoded.format)
        assertEquals(17000, decode(rendered.encoded.bytes).height)
    }
}
