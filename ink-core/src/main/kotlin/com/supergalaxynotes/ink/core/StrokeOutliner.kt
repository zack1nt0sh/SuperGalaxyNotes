package com.supergalaxynotes.ink.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Result of outlining a stroke: a set of closed polygons (interleaved x,y) that must be filled
 * with the NON-ZERO winding rule. All sub-polygons share the same orientation, so overlapping
 * pieces union correctly — the shape is resolution independent (pure vector).
 */
class StrokeOutline(val polygons: List<FloatArray>, val bounds: Box) {
    val vertexCount: Int get() = polygons.sumOf { it.size / 2 }
}

/** Shaped centre-line sample: position and radius (half width) in page points. */
class ShapedSamples(capacity: Int = 64) {
    var xs = FloatArray(capacity); private set
    var ys = FloatArray(capacity); private set
    var rs = FloatArray(capacity); private set
    var size = 0; private set

    fun add(x: Float, y: Float, r: Float) {
        if (size == xs.size) {
            val n = max(8, size * 2)
            xs = xs.copyOf(n); ys = ys.copyOf(n); rs = rs.copyOf(n)
        }
        xs[size] = x; ys[size] = y; rs[size] = r; size++
    }

    fun replaceLast(x: Float, y: Float, r: Float) {
        xs[size - 1] = x; ys[size - 1] = y; rs[size - 1] = r
    }
}

/**
 * Causal (incremental) stroke shaping: streamlining, spacing, pressure/speed -> radius.
 * Because it is causal, the live "wet ink" rendered while the pen is down is the same
 * geometry as the final stroke, so nothing jumps when the pen is lifted.
 */
class StrokeShaper(private val brush: Brush) {
    val samples = ShapedSamples()

    private var hasPrev = false
    private var sx = 0f
    private var sy = 0f
    private var lastT = 0f
    private var radius = 0f
    private var rawX = 0f
    private var rawY = 0f
    private var rawR = 0f

    private val minSpacing = max(0.04f, brush.size * 0.06f)
    private val maxRadius = brush.size * 0.5f

    private fun targetRadius(pressure: Float, speed: Float): Float {
        val s = brush.pressureSensitivity
        val p = pressure.coerceIn(0f, 1f).pow(0.85f)
        var ratio = (1f - s) + s * p
        if (brush.speedThinning > 0f) {
            val v = (speed / 1.6f).coerceIn(0f, 1f) // pt per ms
            ratio *= 1f - brush.speedThinning * v
        }
        return maxRadius * max(ratio, 0.18f)
    }

    /** @return true if a new sample was emitted. */
    fun add(x: Float, y: Float, pressure: Float, timeMs: Float): Boolean {
        rawX = x; rawY = y
        if (!hasPrev) {
            hasPrev = true
            sx = x; sy = y; lastT = timeMs
            radius = targetRadius(pressure, 0f)
            rawR = radius
            samples.add(sx, sy, radius)
            return true
        }
        val k = 1f - brush.streamline
        val nx = sx + (x - sx) * k
        val ny = sy + (y - sy) * k
        val d = Geo.dist(samples.xs[samples.size - 1], samples.ys[samples.size - 1], nx, ny)
        val dt = max(timeMs - lastT, 0.5f)
        val target = targetRadius(pressure, d / dt)
        radius += (target - radius) * 0.4f
        rawR = target
        sx = nx; sy = ny
        if (d < minSpacing) return false
        lastT = timeMs
        samples.add(nx, ny, radius)
        return true
    }

    /** Ends the stroke: pulls the tail onto the real last pen position (removes streamline lag). */
    fun finish() {
        if (!hasPrev) return
        val lx = samples.xs[samples.size - 1]; val ly = samples.ys[samples.size - 1]
        if (Geo.dist(lx, ly, rawX, rawY) >= minSpacing) {
            samples.add(rawX, rawY, (radius + rawR) * 0.5f)
        }
    }
}

object StrokeOutliner {

    fun outline(brush: Brush, pts: StrokePoints): StrokeOutline {
        val shaper = StrokeShaper(brush)
        for (i in 0 until pts.size) shaper.add(pts.xs[i], pts.ys[i], pts.pressures[i], pts.times[i])
        shaper.finish()
        return outline(shaper.samples, 0, shaper.samples.size)
    }

    /** Outlines samples [from, to). */
    fun outline(s: ShapedSamples, from: Int, to: Int): StrokeOutline {
        val n = to - from
        if (n <= 0) return StrokeOutline(emptyList(), Box.EMPTY)
        val sub = subdivide(s, from, to)
        val polys = ArrayList<FloatArray>()
        if (isDot(sub)) {
            var mr = 0f
            for (i in 0 until sub.size) mr = max(mr, sub.rs[i])
            polys += circle(sub.xs[0], sub.ys[0], mr)
        } else {
            splitIntoPieces(sub) { a, b -> polys += piece(sub, a, b) }
        }
        var box = Box.EMPTY
        for (p in polys) box = box.union(boxOf(p))
        return StrokeOutline(polys, box)
    }

    private fun boxOf(p: FloatArray): Box {
        var l = Float.POSITIVE_INFINITY; var t = l; var r = Float.NEGATIVE_INFINITY; var b = r
        var i = 0
        while (i < p.size) {
            val x = p[i]; val y = p[i + 1]
            if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y
            i += 2
        }
        return Box(l, t, r, b)
    }

    private fun isDot(s: ShapedSamples): Boolean {
        if (s.size == 1) return true
        var maxR = 0f
        for (i in 0 until s.size) maxR = max(maxR, s.rs[i])
        val x0 = s.xs[0]; val y0 = s.ys[0]
        for (i in 1 until s.size) if (Geo.dist(x0, y0, s.xs[i], s.ys[i]) > maxR * 0.25f) return false
        return true
    }

    /** Catmull-Rom subdivision so that the centre line stays smooth even at extreme zoom. */
    private fun subdivide(s: ShapedSamples, from: Int, to: Int): ShapedSamples {
        val out = ShapedSamples(max(8, (to - from) * 2))
        fun px(i: Int) = s.xs[i.coerceIn(from, to - 1)]
        fun py(i: Int) = s.ys[i.coerceIn(from, to - 1)]
        out.add(s.xs[from], s.ys[from], s.rs[from])
        for (i in from until to - 1) {
            val x1 = s.xs[i]; val y1 = s.ys[i]; val x2 = s.xs[i + 1]; val y2 = s.ys[i + 1]
            val len = Geo.dist(x1, y1, x2, y2)
            val maxSeg = max(0.35f, min(s.rs[i], s.rs[i + 1]) * 0.6f)
            val steps = min(32, ceil(len / maxSeg).toInt())
            if (steps > 1) {
                val x0 = px(i - 1); val y0 = py(i - 1); val x3 = px(i + 2); val y3 = py(i + 2)
                for (k in 1 until steps) {
                    val t = k.toFloat() / steps
                    out.add(catmull(x0, x1, x2, x3, t), catmull(y0, y1, y2, y3, t), s.rs[i] + (s.rs[i + 1] - s.rs[i]) * t)
                }
            }
            out.add(x2, y2, s.rs[i + 1])
        }
        return out
    }

    private fun catmull(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
        val t2 = t * t; val t3 = t2 * t
        return 0.5f * (2f * p1 + (-p0 + p2) * t + (2f * p0 - 5f * p1 + 4f * p2 - p3) * t2 + (-p0 + 3f * p1 - 3f * p2 + p3) * t3)
    }

    /**
     * Splits the centre line wherever a ribbon offset would fold over itself (sharp corner or
     * curvature radius smaller than the half width). Each piece gets round caps, so the union of
     * the pieces is exactly the swept-disc shape of the stroke.
     */
    private inline fun splitIntoPieces(s: ShapedSamples, emit: (Int, Int) -> Unit) {
        // Remove zero-length segments first by skipping duplicates during the walk.
        var start = 0
        var prev = 0
        var i = 1
        val n = s.size
        while (i < n) {
            if (Geo.dist(s.xs[prev], s.ys[prev], s.xs[i], s.ys[i]) < 1e-4f) { i++; continue }
            // find next distinct point after i
            var j = i + 1
            while (j < n && Geo.dist(s.xs[i], s.ys[i], s.xs[j], s.ys[j]) < 1e-4f) j++
            if (j < n) {
                val ax = s.xs[i] - s.xs[prev]; val ay = s.ys[i] - s.ys[prev]
                val bx = s.xs[j] - s.xs[i]; val by = s.ys[j] - s.ys[i]
                val la = sqrt(ax * ax + ay * ay); val lb = sqrt(bx * bx + by * by)
                val cosT = ((ax * bx + ay * by) / (la * lb)).coerceIn(-1f, 1f)
                val theta = acos(cosT)
                if (theta > SHARP_TURN || theta * s.rs[i] > min(la, lb)) {
                    emit(start, i)
                    start = i
                }
            }
            prev = i
            i = j
        }
        emit(start, prev)
    }

    private const val SHARP_TURN = (PI / 3).toFloat()

    /** Ribbon polygon with round caps for samples [a, b] (inclusive). */
    private fun piece(s: ShapedSamples, a: Int, b: Int): FloatArray {
        if (a == b) return circle(s.xs[a], s.ys[a], s.rs[a])
        // collect distinct indices
        val idx = IntArray(b - a + 1)
        var m = 0
        idx[m++] = a
        for (i in a + 1..b) {
            val p = idx[m - 1]
            if (Geo.dist(s.xs[p], s.ys[p], s.xs[i], s.ys[i]) >= 1e-4f) idx[m++] = i
        }
        if (m == 1) return circle(s.xs[a], s.ys[a], s.rs[a])

        val nx = FloatArray(m); val ny = FloatArray(m)
        for (k in 0 until m) {
            val p0 = idx[max(0, k - 1)]; val p1 = idx[min(m - 1, k + 1)]
            var dx = s.xs[p1] - s.xs[p0]; var dy = s.ys[p1] - s.ys[p0]
            var l = sqrt(dx * dx + dy * dy)
            if (l < 1e-6f) { // fallback to forward segment
                val q = idx[min(m - 1, k + 1)]; val r = idx[k]
                dx = s.xs[q] - s.xs[r]; dy = s.ys[q] - s.ys[r]; l = max(sqrt(dx * dx + dy * dy), 1e-6f)
            }
            nx[k] = -dy / l; ny[k] = dx / l
        }
        val out = FloatList(m * 4 + 64)
        // left side forward
        for (k in 0 until m) {
            val i = idx[k]
            out.add(s.xs[i] + nx[k] * s.rs[i], s.ys[i] + ny[k] * s.rs[i])
        }
        // end cap: from angle(n) decreasing by PI
        run {
            val i = idx[m - 1]
            arc(out, s.xs[i], s.ys[i], s.rs[i], atan2(ny[m - 1], nx[m - 1]), includeStart = false, includeEnd = false)
        }
        // right side backward
        for (k in m - 1 downTo 0) {
            val i = idx[k]
            out.add(s.xs[i] - nx[k] * s.rs[i], s.ys[i] - ny[k] * s.rs[i])
        }
        // start cap: from angle(-n) decreasing by PI
        run {
            val i = idx[0]
            arc(out, s.xs[i], s.ys[i], s.rs[i], atan2(-ny[0], -nx[0]), includeStart = false, includeEnd = false)
        }
        return out.toArray()
    }

    private fun segmentsFor(r: Float): Int = (8 + r * 5f).toInt().coerceIn(8, 40)

    /** Half circle from [startAngle] going clockwise-decreasing by PI. */
    private fun arc(out: FloatList, cx: Float, cy: Float, r: Float, startAngle: Float, includeStart: Boolean, includeEnd: Boolean = true) {
        val n = segmentsFor(r)
        val first = if (includeStart) 0 else 1
        val last = if (includeEnd) n else n - 1
        for (k in first..last) {
            val ang = startAngle - PI.toFloat() * k / n
            out.add(cx + cos(ang) * r, cy + sin(ang) * r)
        }
    }

    fun circle(cx: Float, cy: Float, r: Float): FloatArray {
        val n = segmentsFor(r) * 2
        val out = FloatArray(n * 2)
        for (k in 0 until n) {
            val ang = -2.0 * PI * k / n
            out[2 * k] = cx + (cos(ang) * r).toFloat()
            out[2 * k + 1] = cy + (sin(ang) * r).toFloat()
        }
        return out
    }

    @Suppress("unused")
    internal fun orientationSign(poly: FloatArray): Int {
        val a = Geo.signedArea(poly)
        return if (abs(a) < 1e-9f) 0 else if (a > 0) 1 else -1
    }
}

/** Minimal growable float list (avoids boxing). */
internal class FloatList(capacity: Int) {
    private var data = FloatArray(capacity)
    var size = 0; private set
    fun add(x: Float, y: Float) {
        if (size + 2 > data.size) data = data.copyOf(max(data.size * 2, size + 2))
        data[size++] = x; data[size++] = y
    }
    fun toArray(): FloatArray = data.copyOf(size)
}
