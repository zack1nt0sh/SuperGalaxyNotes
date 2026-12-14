package com.supergalaxynotes.app.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.supergalaxynotes.ink.android.InkPainter
import com.supergalaxynotes.ink.core.Page
import com.supergalaxynotes.ink.core.PageBackground
import com.supergalaxynotes.ink.core.Stroke
import java.io.File

object Thumbnails {
    const val FILE = "thumb.png"
    private const val WIDTH = 360

    /** Renders the cover page (background + vector ink). Blocking; call off the main thread. */
    fun write(dir: File, page: Page, strokes: List<Stroke>, sourcePdf: File?) {
        val scale = WIDTH / page.width
        val bmp = Bitmap.createBitmap(WIDTH, (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val bg = page.background
        if (bg is PageBackground.Pdf && sourcePdf != null && sourcePdf.isFile) {
            runCatching {
                ParcelFileDescriptor.open(sourcePdf, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                    PdfRenderer(fd).use { r ->
                        r.openPage(bg.pageIndex).use { p ->
                            val pb = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
                            pb.eraseColor(Color.WHITE)
                            p.render(pb, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            c.drawBitmap(pb, null, RectF(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat()), null)
                            pb.recycle()
                        }
                    }
                }
            }
        }
        c.save()
        c.scale(scale, scale)
        if (bg is PageBackground.Template) InkPainter.drawPaper(c, page)
        InkPainter.drawStrokes(c, strokes)
        c.restore()
        val tmp = File(dir, "$FILE.tmp")
        tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        tmp.renameTo(File(dir, FILE))
        bmp.recycle()
    }

    fun load(dir: File): Bitmap? = File(dir, FILE).takeIf { it.isFile }?.let { BitmapFactory.decodeFile(it.path) }
}
