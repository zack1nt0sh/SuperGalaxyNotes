package com.supergalaxynotes.app.pdf

import com.supergalaxynotes.ink.core.BrushType
import com.supergalaxynotes.ink.core.Notebook
import com.supergalaxynotes.ink.core.Page
import com.supergalaxynotes.ink.core.PageBackground
import com.supergalaxynotes.ink.core.Stroke
import com.supergalaxynotes.ink.core.StrokeOutliner
import com.supergalaxynotes.ink.core.TemplateGeometry
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.blend.BlendMode
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix
import java.io.File
import java.io.OutputStream

/**
 * Vector PDF export.
 *
 * Unlike Samsung Notes (which defaults to rasterising each page — PDF_EXPORT_TYPE_IMAGE), every
 * stroke is written as a filled vector path, and imported PDF pages are copied as-is (text stays
 * selectable, drawings stay vector). Zooming the exported file never shows pixels.
 */
object PdfExporter {

    /** @param strokesOf snapshot accessor so the caller can export from a consistent state. */
    fun export(
        nb: Notebook,
        sourcePdf: File?,
        out: OutputStream,
        strokesOf: (Page) -> List<Stroke> = { it.strokes },
    ) {
        val src = sourcePdf?.takeIf { it.isFile }?.let { PDDocument.load(it) }
        try {
            PDDocument().use { doc ->
                doc.documentInformation.title = nb.title
                doc.documentInformation.creator = "SuperGalaxyNotes"
                for (page in nb.pages) {
                    val bg = page.background
                    val pd: PDPage
                    val m: Matrix
                    if (bg is PageBackground.Pdf && src != null && bg.pageIndex < src.numberOfPages) {
                        pd = doc.importPage(src.getPage(bg.pageIndex))
                        m = matrixFor(pd, page)
                    } else {
                        pd = PDPage(PDRectangle(page.width, page.height))
                        doc.addPage(pd)
                        m = Matrix(1f, 0f, 0f, -1f, 0f, page.height)
                    }
                    PDPageContentStream(doc, pd, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                        cs.saveGraphicsState()
                        cs.transform(m)
                        if (bg is PageBackground.Template) drawTemplate(cs, page, bg)
                        drawStrokes(cs, strokesOf(page))
                        cs.restoreGraphicsState()
                    }
                }
                doc.save(out)
            }
        } finally {
            src?.close()
        }
    }

    /** Maps page coordinates (points, origin top-left, as displayed) to PDF user space. */
    private fun matrixFor(pd: PDPage, page: Page): Matrix {
        val box = pd.cropBox
        val rot = ((pd.rotation % 360) + 360) % 360
        val dispW = if (rot % 180 == 0) box.width else box.height
        val dispH = if (rot % 180 == 0) box.height else box.width
        val sx = dispW / page.width
        val sy = dispH / page.height
        val llx = box.lowerLeftX; val lly = box.lowerLeftY
        val urx = box.upperRightX; val ury = box.upperRightY
        return when (rot) {
            90 -> Matrix(0f, sx, sy, 0f, llx, lly)
            180 -> Matrix(-sx, 0f, 0f, sy, urx, lly)
            270 -> Matrix(0f, -sx, -sy, 0f, urx, ury)
            else -> Matrix(sx, 0f, 0f, -sy, llx, ury)
        }
    }

    private fun PDPageContentStream.fillColor(argb: Int) =
        setNonStrokingColor(((argb shr 16) and 0xFF) / 255f, ((argb shr 8) and 0xFF) / 255f, (argb and 0xFF) / 255f)

    private fun PDPageContentStream.strokeColor(argb: Int) =
        setStrokingColor(((argb shr 16) and 0xFF) / 255f, ((argb shr 8) and 0xFF) / 255f, (argb and 0xFF) / 255f)

    private fun PDPageContentStream.polygons(polys: List<FloatArray>) {
        for (p in polys) {
            if (p.size < 6) continue
            moveTo(p[0], p[1])
            var i = 2
            while (i < p.size) { lineTo(p[i], p[i + 1]); i += 2 }
            closePath()
        }
    }

    private fun drawTemplate(cs: PDPageContentStream, page: Page, bg: PageBackground.Template) {
        if ((bg.paperColor and 0xFFFFFF) != 0xFFFFFF) {
            cs.fillColor(bg.paperColor)
            cs.addRect(0f, 0f, page.width, page.height)
            cs.fill()
        }
        val paper = TemplateGeometry.build(page)
        for (l in paper.lines) {
            cs.strokeColor(l.color)
            cs.setLineWidth(l.width)
            cs.moveTo(l.x0, l.y0); cs.lineTo(l.x1, l.y1)
            cs.stroke()
        }
        if (paper.dots.isNotEmpty()) {
            cs.fillColor(paper.dotColor)
            cs.polygons(paper.dots.map { StrokeOutliner.circle(it.x, it.y, it.r) })
            cs.fill()
        }
    }

    private fun drawStrokes(cs: PDPageContentStream, strokes: List<Stroke>) {
        val ordered = strokes.filter { it.brush.type == BrushType.HIGHLIGHTER } + strokes.filter { it.brush.type != BrushType.HIGHLIGHTER }
        for (s in ordered) {
            val alpha = s.brush.alpha / 255f
            val translucent = alpha < 0.999f
            if (translucent) {
                cs.saveGraphicsState()
                cs.setGraphicsStateParameters(PDExtendedGraphicsState().apply {
                    nonStrokingAlphaConstant = alpha
                    if (s.brush.type == BrushType.HIGHLIGHTER) blendMode = BlendMode.MULTIPLY
                })
            }
            cs.fillColor(s.brush.color)
            cs.polygons(s.outline.polygons)
            cs.fill() // non-zero winding: pieces of a stroke union without double-darkening
            if (translucent) cs.restoreGraphicsState()
        }
    }
}
