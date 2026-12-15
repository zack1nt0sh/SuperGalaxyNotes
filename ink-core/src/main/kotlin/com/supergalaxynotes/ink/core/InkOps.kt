package com.supergalaxynotes.ink.core

import kotlin.math.max
import kotlin.math.min

/** Geometric editing operations (eraser, lasso, transforms). Pure functions: they never mutate. */
object InkOps {

    class Replacement(val removed: List<Stroke>, val added: List<Stroke>) {
        val isEmpty get() = removed.isEmpty() && added.isEmpty()
    }

    private fun segBox(x0: Float, y0: Float, x1: Float, y1: Float, r: Float) =
        Box(min(x0, x1) - r, min(y0, y1) - r, max(x0, x1) + r, max(y0, y1) + r)

    private fun hitRadius(s: Stroke) = s.brush.size * 0.45f

    /** Does the eraser segment (radius [r]) touch the stroke? */
    fun hits(s: Stroke, x0: Float, y0: Float, x1: Float, y1: Float, r: Float): Boolean {
        val reach = r + hitRadius(s)
        if (!s.bounds.intersects(segBox(x0, y0, x1, y1, r))) return false
        val p = s.points
        val reach2 = reach * reach
        if (p.size == 1) return Geo.pointSegDist2(p.xs[0], p.ys[0], x0, y0, x1, y1) <= reach2
        for (i in 0 until p.size - 1) {
            if (Geo.segSegDist2(p.xs[i], p.ys[i], p.xs[i + 1], p.ys[i + 1], x0, y0, x1, y1) <= reach2) return true
        }
        return false
    }

    /** Whole-stroke eraser. */
    fun eraseStrokes(strokes: List<Stroke>, x0: Float, y0: Float, x1: Float, y1: Float, r: Float): Replacement =
        Replacement(strokes.filter { hits(it, x0, y0, x1, y1, r) }, emptyList())

    /**
     * Precise ("pixel") eraser that stays vector: points under the eraser are removed and the
     * stroke is split into the remaining runs.
     */
    fun erasePartial(strokes: List<Stroke>, x0: Float, y0: Float, x1: Float, y1: Float, r: Float): Replacement {
        val removed = ArrayList<Stroke>()
        val added = ArrayList<Stroke>()
        for (s in strokes) {
            if (!hits(s, x0, y0, x1, y1, r)) continue
            val p = s.points
            val reach = r + hitRadius(s) * 0.5f
            val reach2 = reach * reach
            val keep = BooleanArray(p.size) { i -> Geo.pointSegDist2(p.xs[i], p.ys[i], x0, y0, x1, y1) > reach2 }
            val runs = ArrayList<IntRange>()
            var runStart = -1
            for (i in 0 until p.size) {
                if (!keep[i]) {
                    if (runStart >= 0) runs += runStart until i
                    runStart = -1
                    continue
                }
                // the segment between two kept points may still cross the eraser (fast pen move)
                if (runStart >= 0 && Geo.segSegDist2(p.xs[i - 1], p.ys[i - 1], p.xs[i], p.ys[i], x0, y0, x1, y1) <= reach2) {
                    runs += runStart until i
                    runStart = -1
                }
                if (runStart < 0) runStart = i
            }
            if (runStart >= 0) runs += runStart until p.size
            // Touched only by the stroke's width: leave it alone.
            if (runs.size == 1 && runs[0].first == 0 && runs[0].last == p.size - 1) continue
            removed += s
            for (r in runs) added += Stroke(Stroke.newId(), s.brush, p.slice(r.first, r.last + 1))
        }
        return Replacement(removed, added)
    }

    /** Strokes whose sampled points lie mostly inside the closed lasso polygon. */
    fun lassoSelect(strokes: List<Stroke>, lasso: FloatArray): List<Stroke> {
        if (lasso.size < 6) return emptyList()
        val lx = FloatArray(lasso.size / 2) { lasso[2 * it] }
        val ly = FloatArray(lasso.size / 2) { lasso[2 * it + 1] }
        val lb = Box.of(lx, ly)
        return strokes.filter { s ->
            if (!s.bounds.intersects(lb)) return@filter false
            val p = s.points
            val step = max(1, p.size / 48)
            var inside = 0; var total = 0
            var i = 0
            while (i < p.size) {
                total++
                if (Geo.pointInPolygon(p.xs[i], p.ys[i], lasso)) inside++
                i += step
            }
            total > 0 && inside * 2 >= total
        }
    }

    fun transform(strokes: List<Stroke>, m: Affine): Replacement = Replacement(strokes, strokes.map { it.transformed(m) })

    fun recolor(strokes: List<Stroke>, color: Int): Replacement =
        Replacement(strokes, strokes.map { s ->
            // keep highlighter translucency
            val a = if (s.brush.type == BrushType.HIGHLIGHTER) (s.brush.color ushr 24) else (color ushr 24)
            s.withBrush(s.brush.copy(color = (a shl 24) or (color and 0xFFFFFF)))
        })

    fun boundsOf(strokes: List<Stroke>): Box = strokes.fold(Box.EMPTY) { acc, s -> acc.union(s.bounds) }
}
