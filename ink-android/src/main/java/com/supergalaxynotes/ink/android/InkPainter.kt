package com.supergalaxynotes.ink.android

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import com.supergalaxynotes.ink.core.BrushType
import com.supergalaxynotes.ink.core.Page
import com.supergalaxynotes.ink.core.PageBackground
import com.supergalaxynotes.ink.core.Stroke
import com.supergalaxynotes.ink.core.StrokeOutline
import com.supergalaxynotes.ink.core.TemplateGeometry
import java.util.WeakHashMap

/**
 * Draws pages and strokes with plain [Canvas] vector operations. Everything is expressed in
 * page points; callers set the canvas matrix for zoom, so zooming never loses sharpness.
 */
object InkPainter {

    private val pathCache = WeakHashMap<Stroke, Path>()
    private val templateCache = WeakHashMap<Page, Pair<PageBackground, Path>>()
    private val dotsCache = WeakHashMap<Page, Pair<PageBackground, Path>>()

    // Paints are per thread: thumbnails / exports render on background threads.
    private val fillTl = ThreadLocal.withInitial { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL } }
    private val lineTl = ThreadLocal.withInitial { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT } }
    private val fill: Paint get() = fillTl.get()!!
    private val line: Paint get() = lineTl.get()!!

    fun outlineToPath(o: StrokeOutline, into: Path = Path()): Path {
        into.fillType = Path.FillType.WINDING
        for (poly in o.polygons) {
            if (poly.size < 4) continue
            into.moveTo(poly[0], poly[1])
            var i = 2
            while (i < poly.size) { into.lineTo(poly[i], poly[i + 1]); i += 2 }
            into.close()
        }
        return into
    }

    fun polygonsToPath(polys: List<FloatArray>, into: Path = Path()): Path {
        into.fillType = Path.FillType.WINDING
        for (poly in polys) {
            if (poly.size < 4) continue
            into.moveTo(poly[0], poly[1])
            var i = 2
            while (i < poly.size) { into.lineTo(poly[i], poly[i + 1]); i += 2 }
            into.close()
        }
        return into
    }

    @Synchronized
    fun pathOf(s: Stroke): Path = pathCache.getOrPut(s) { outlineToPath(s.outline) }

    fun paintFor(s: Stroke, p: Paint = fill): Paint {
        p.color = s.brush.color
        p.style = Paint.Style.FILL
        p.isAntiAlias = true
        return p
    }

    fun drawStroke(canvas: Canvas, s: Stroke, paint: Paint = fill) {
        canvas.drawPath(pathOf(s), paintFor(s, paint))
    }

    /**
     * Draws strokes in page order. Highlighters are drawn first so ink stays crisp on top of
     * them (same behaviour as paper highlighters).
     */
    fun drawStrokes(canvas: Canvas, strokes: List<Stroke>, clipLeft: Float = Float.NEGATIVE_INFINITY, clipTop: Float = Float.NEGATIVE_INFINITY,
                    clipRight: Float = Float.POSITIVE_INFINITY, clipBottom: Float = Float.POSITIVE_INFINITY, skip: Set<Long>? = null) {
        for (pass in 0..1) {
            for (s in strokes) {
                if ((s.brush.type == BrushType.HIGHLIGHTER) != (pass == 0)) continue
                if (skip != null && s.id in skip) continue
                val b = s.bounds
                if (b.right < clipLeft || b.left > clipRight || b.bottom < clipTop || b.top > clipBottom) continue
                drawStroke(canvas, s)
            }
        }
    }

    /** Paper colour + vector template lines. */
    fun drawPaper(canvas: Canvas, page: Page, drawPaperColor: Boolean = true) {
        val bg = page.background
        if (drawPaperColor) {
            fill.color = if (bg is PageBackground.Template) bg.paperColor else Color.WHITE
            canvas.drawRect(0f, 0f, page.width, page.height, fill)
        }
        if (bg !is PageBackground.Template) return
        val paper = TemplateGeometry.build(page)
        if (paper.lines.isNotEmpty()) {
            for (l in paper.lines) {
                line.color = l.color
                line.strokeWidth = l.width
                canvas.drawLine(l.x0, l.y0, l.x1, l.y1, line)
            }
        }
        if (paper.dots.isNotEmpty()) {
            val path = synchronized(this) {
                val cached = dotsCache[page]
                if (cached != null && cached.first == bg) cached.second else Path().also { p ->
                    for (d in paper.dots) p.addCircle(d.x, d.y, d.r, Path.Direction.CW)
                    dotsCache[page] = bg to p
                }
            }
            fill.color = paper.dotColor
            canvas.drawPath(path, fill)
        }
    }

    @Suppress("unused")
    internal fun clearCaches() = synchronized(this) { pathCache.clear(); templateCache.clear(); dotsCache.clear() }
}
