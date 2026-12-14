package com.supergalaxynotes.ink.core

/**
 * Vector geometry of generated paper templates. Shared by the screen renderer and the PDF
 * exporter, so exported pages look exactly like the screen.
 */
object TemplateGeometry {
    class Line(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val width: Float, val color: Int)
    class Dot(val x: Float, val y: Float, val r: Float)

    class Paper(val lines: List<Line>, val dots: List<Dot>, val dotColor: Int)

    fun build(page: Page): Paper {
        val bg = page.background as? PageBackground.Template ?: return Paper(emptyList(), emptyList(), 0)
        val w = page.width; val h = page.height; val sp = bg.spacing
        val lines = ArrayList<Line>()
        val dots = ArrayList<Dot>()
        val thin = 0.6f
        val accent = 0xFFE8A0A0.toInt()
        when (bg.kind) {
            TemplateKind.BLANK -> {}
            TemplateKind.RULED -> {
                var y = sp * 3
                while (y < h - sp * 0.5f) { lines += Line(0f, y, w, y, thin, bg.lineColor); y += sp }
                lines += Line(sp * 3, 0f, sp * 3, h, thin, accent)
            }
            TemplateKind.GRID -> {
                var y = sp
                while (y < h) { lines += Line(0f, y, w, y, thin * 0.8f, bg.lineColor); y += sp }
                var x = sp
                while (x < w) { lines += Line(x, 0f, x, h, thin * 0.8f, bg.lineColor); x += sp }
            }
            TemplateKind.DOTTED -> {
                var y = sp
                while (y < h) {
                    var x = sp
                    while (x < w) { dots += Dot(x, y, 0.9f); x += sp }
                    y += sp
                }
            }
            TemplateKind.CORNELL -> {
                val cueX = w * 0.3f
                val summaryY = h * 0.8f
                var y = sp * 3
                while (y < summaryY) { lines += Line(cueX, y, w, y, thin, bg.lineColor); y += sp }
                lines += Line(cueX, sp * 2, cueX, summaryY, 1f, accent)
                lines += Line(0f, summaryY, w, summaryY, 1f, accent)
                lines += Line(0f, sp * 2, w, sp * 2, 1f, accent)
            }
        }
        return Paper(lines, dots, bg.lineColor)
    }
}
