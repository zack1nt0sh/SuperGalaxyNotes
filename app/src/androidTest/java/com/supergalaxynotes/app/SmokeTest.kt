package com.supergalaxynotes.app

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.supergalaxynotes.app.data.AppViewModel
import com.supergalaxynotes.app.data.ToolKind
import com.supergalaxynotes.app.pdf.PdfExporter
import com.supergalaxynotes.ink.android.InkCanvasView
import com.supergalaxynotes.ink.core.PaperSize
import com.supergalaxynotes.ink.core.TemplateKind
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.cos
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class SmokeTest {
    private val instr = InstrumentationRegistry.getInstrumentation()
    private val shots: File by lazy { File(instr.targetContext.getExternalFilesDir(null), "screens").apply { mkdirs() } }

    private fun shot(name: String) {
        instr.waitForIdleSync(); SystemClock.sleep(400)
        val bmp = instr.uiAutomation.takeScreenshot() ?: return
        File(shots, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun findCanvas(v: View): InkCanvasView? {
        if (v is InkCanvasView) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findCanvas(v.getChildAt(i))?.let { return it }
        return null
    }

    /** Injects a real stylus stroke (TOOL_TYPE_STYLUS, pressure varies) through the input pipeline. */
    private fun stylusStroke(points: List<Pair<Float, Float>>, button: Int = 0) {
        val down = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        fun ev(action: Int, i: Int): MotionEvent {
            val (x, y) = points[i]
            val c = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.35f + 0.6f * sin(Math.PI * i / points.size).toFloat(); size = 0.01f }
            return MotionEvent.obtain(down, down + i * 8L, action, 1, props, arrayOf(c), 0, button, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
        }
        instr.uiAutomation.injectInputEvent(ev(MotionEvent.ACTION_DOWN, 0), true)
        for (i in 1 until points.size - 1) instr.uiAutomation.injectInputEvent(ev(MotionEvent.ACTION_MOVE, i), true)
        instr.uiAutomation.injectInputEvent(ev(MotionEvent.ACTION_UP, points.size - 1), true)
        instr.waitForIdleSync()
    }

    private fun handwriting(ox: Float, oy: Float, s: Float): List<List<Pair<Float, Float>>> = listOf(
        // a loopy cursive line
        (0..80).map { t -> val a = t / 80f * 12f; (ox + t * s * 0.012f + s * 0.12f * cos(a)) to (oy + s * 0.16f * sin(a)) },
        // underline
        (0..30).map { t -> (ox + t * s * 0.03f) to (oy + s * 0.35f + (t % 7) * 0.3f) },
        // a circle
        (0..60).map { t -> val a = t / 60f * 6.4f; (ox + s * 0.9f + s * 0.2f * cos(a)) to (oy + s * 0.75f + s * 0.2f * sin(a)) },
    )

    @Test
    fun writeZoomEraseExport() {
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            lateinit var vm: AppViewModel
            sc.onActivity { a ->
                vm = ViewModelProvider(a)[AppViewModel::class.java]
                vm.tools.kind = ToolKind.PEN
                vm.createNotebook("Smoke test", PaperSize.A4, TemplateKind.RULED)
            }
            instr.waitForIdleSync(); SystemClock.sleep(800)
            var canvas: InkCanvasView? = null
            sc.onActivity { a -> canvas = findCanvas(a.window.decorView) }
            val c = canvas!!
            val loc = IntArray(2).also { c.getLocationOnScreen(it) }
            // geometry relative to the smaller side so it works in portrait and landscape
            val scale = minOf(c.width, c.height) * 0.45f
            val x0 = loc[0] + c.width * 0.15f
            val y0 = loc[1] + c.height * 0.12f + scale * 0.3f
            for (stroke in handwriting(x0, y0, scale)) stylusStroke(stroke)
            val page = c.notebook!!.pages[0]
            assertEquals("Smoke test", c.notebook!!.title)
            assertEquals("stylus strokes should be committed", 3, page.strokes.size)
            shot("01_written")
            var undoEnabled = false
            sc.onActivity { undoEnabled = vm.tabs.first { it.notebook === c.notebook }.history.canUndo }
            assertTrue(undoEnabled)

            // S Pen side button held -> eraser (vector split, stays undoable)
            stylusStroke((0..20).map { t -> (x0 + scale * 0.5f) to (y0 - scale * 0.22f + t * scale * 0.032f) }, MotionEvent.BUTTON_STYLUS_PRIMARY)
            assertTrue("side-button erase should split strokes", page.strokes.size > 3)
            shot("02_erased")
            sc.onActivity { vm.tabs.first { it.notebook === c.notebook }.history.undo() }
            instr.waitForIdleSync()
            assertEquals(3, page.strokes.size)

            // zoom 6x into the circle: ink must stay sharp (vector)
            sc.onActivity {
                val vs = c.viewState(); val z = c.zoom
                val cx = vs.docX + (x0 + scale * 0.9f - loc[0]) / z
                val cy = vs.docY + (y0 + scale * 0.75f - loc[1]) / z
                val nz = z / vs.zoomOverFit * 6f
                c.restoreViewState(InkCanvasView.ViewState(6f, cx - c.width / 2f / nz, cy - c.height / 2f / nz))
            }
            shot("03_zoomed")

            // export -> vector PDF without images
            val out = File(instr.targetContext.cacheDir, "smoke.pdf")
            out.outputStream().use { PdfExporter.export(c.notebook!!, null, it) }
            PDDocument.load(out).use { d ->
                assertEquals(1, d.numberOfPages)
                val res = d.getPage(0).resources
                assertTrue("exported page must not contain raster images", res == null || res.xObjectNames.none())
            }
            assertTrue(out.length() > 1000)
            out.copyTo(File(shots, "smoke.pdf"), overwrite = true)
        }
    }

    @Test
    fun importAnnotateExportKeepsOriginalPdf() {
        val ctx = instr.targetContext
        // build a source PDF containing real text
        val src = File(ctx.cacheDir, "source-in.pdf")
        PdfDocument().apply {
            for (n in 1..2) {
                val p = startPage(PdfDocument.PageInfo.Builder(595, 842, n).create())
                p.canvas.drawText("Hello Galaxy page $n", 72f, 100f, Paint().apply { textSize = 24f; color = Color.BLACK })
                finishPage(p)
            }
            src.outputStream().use { writeTo(it) }
            close()
        }
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            lateinit var vm: AppViewModel
            sc.onActivity { a -> vm = ViewModelProvider(a)[AppViewModel::class.java]; vm.importPdf(Uri.fromFile(src)) }
            // wait for import + open
            val deadline = SystemClock.uptimeMillis() + 15_000
            while (SystemClock.uptimeMillis() < deadline) {
                instr.waitForIdleSync()
                var ok = false
                sc.onActivity { ok = vm.activeTab >= 0 && vm.tabs[vm.activeTab].pdf != null }
                if (ok) break
                SystemClock.sleep(200)
            }
            SystemClock.sleep(1500)
            var canvas: InkCanvasView? = null
            sc.onActivity { a -> canvas = findCanvas(a.window.decorView) }
            val c = canvas!!
            val loc = IntArray(2).also { c.getLocationOnScreen(it) }
            val s2 = minOf(c.width, c.height) * 0.45f
            for (stroke in handwriting(loc[0] + c.width * 0.2f, loc[1] + c.height * 0.12f + s2 * 0.3f, s2)) stylusStroke(stroke)
            shot("04_pdf_annotated")
            val tab = vm.tabs[vm.activeTab]
            assertEquals(2, tab.notebook.pages.size)
            assertEquals(3, tab.notebook.pages[0].strokes.size)
            val out = File(ctx.cacheDir, "annotated.pdf")
            out.outputStream().use { PdfExporter.export(tab.notebook, vm.store.sourcePdfFile(tab.notebook), it) }
            PDDocument.load(out).use { d ->
                assertEquals(2, d.numberOfPages)
                val text = PDFTextStripper().getText(d)
                assertTrue("original text must survive export: $text", text.contains("Hello Galaxy page 1") && text.contains("Hello Galaxy page 2"))
            }
            out.copyTo(File(shots, "annotated.pdf"), overwrite = true)
        }
    }
}
