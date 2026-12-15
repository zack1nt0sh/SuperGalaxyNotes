package com.supergalaxynotes.ink.core

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Axis-aligned rectangle in page coordinates (points, 1/72 inch, y grows downward). */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
    val isEmpty: Boolean get() = right < left || bottom < top

    fun intersects(o: Box): Boolean =
        !isEmpty && !o.isEmpty && left <= o.right && o.left <= right && top <= o.bottom && o.top <= bottom

    fun contains(x: Float, y: Float): Boolean = x in left..right && y in top..bottom

    fun inset(d: Float) = Box(left - d, top - d, right + d, bottom + d)

    fun union(o: Box): Box = when {
        isEmpty -> o
        o.isEmpty -> this
        else -> Box(min(left, o.left), min(top, o.top), max(right, o.right), max(bottom, o.bottom))
    }

    companion object {
        val EMPTY = Box(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY)

        fun of(xs: FloatArray, ys: FloatArray, count: Int = xs.size): Box {
            if (count == 0) return EMPTY
            var l = xs[0]; var r = xs[0]; var t = ys[0]; var b = ys[0]
            for (i in 1 until count) {
                val x = xs[i]; val y = ys[i]
                if (x < l) l = x
                if (x > r) r = x
                if (y < t) t = y
                if (y > b) b = y
            }
            return Box(l, t, r, b)
        }
    }
}

/**
 * 2D affine transform:  x' = a*x + c*y + e ;  y' = b*x + d*y + f
 * (same layout as PDF's `cm` operator and android.graphics.Matrix's affine part).
 */
data class Affine(
    val a: Float = 1f, val b: Float = 0f,
    val c: Float = 0f, val d: Float = 1f,
    val e: Float = 0f, val f: Float = 0f,
) {
    fun mapX(x: Float, y: Float) = a * x + c * y + e
    fun mapY(x: Float, y: Float) = b * x + d * y + f

    /** Returns `this ∘ other` : apply [other] first, then this. */
    fun concat(other: Affine) = Affine(
        a = a * other.a + c * other.b,
        b = b * other.a + d * other.b,
        c = a * other.c + c * other.d,
        d = b * other.c + d * other.d,
        e = a * other.e + c * other.f + e,
        f = b * other.e + d * other.f + f,
    )

    /** Uniform-ish scale factor of the transform (geometric mean), used to scale stroke widths. */
    val scaleFactor: Float get() = sqrt(abs(a * d - b * c))

    val isIdentity: Boolean get() = this == IDENTITY

    fun invert(): Affine {
        val det = a * d - b * c
        require(abs(det) > 1e-12f) { "Singular transform" }
        val ia = d / det
        val ib = -b / det
        val ic = -c / det
        val id = a / det
        return Affine(ia, ib, ic, id, -(ia * e + ic * f), -(ib * e + id * f))
    }

    companion object {
        val IDENTITY = Affine()
        fun translate(dx: Float, dy: Float) = Affine(e = dx, f = dy)
        fun scale(sx: Float, sy: Float = sx, px: Float = 0f, py: Float = 0f) =
            Affine(a = sx, d = sy, e = px - sx * px, f = py - sy * py)
        fun rotate(radians: Float, px: Float = 0f, py: Float = 0f): Affine {
            val cs = cos(radians); val sn = sin(radians)
            return translate(px, py).concat(Affine(cs, sn, -sn, cs)).concat(translate(-px, -py))
        }
    }
}

internal object Geo {
    fun dist(x0: Float, y0: Float, x1: Float, y1: Float): Float {
        val dx = x1 - x0; val dy = y1 - y0
        return sqrt(dx * dx + dy * dy)
    }

    /** Squared distance from point p to segment ab. */
    fun pointSegDist2(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val vx = bx - ax; val vy = by - ay
        val wx = px - ax; val wy = py - ay
        val len2 = vx * vx + vy * vy
        val t = if (len2 <= 1e-12f) 0f else ((wx * vx + wy * vy) / len2).coerceIn(0f, 1f)
        val dx = wx - t * vx; val dy = wy - t * vy
        return dx * dx + dy * dy
    }

    /** Squared distance between segments p0p1 and q0q1. */
    fun segSegDist2(
        p0x: Float, p0y: Float, p1x: Float, p1y: Float,
        q0x: Float, q0y: Float, q1x: Float, q1y: Float,
    ): Float {
        if (segmentsIntersect(p0x, p0y, p1x, p1y, q0x, q0y, q1x, q1y)) return 0f
        return min(
            min(pointSegDist2(p0x, p0y, q0x, q0y, q1x, q1y), pointSegDist2(p1x, p1y, q0x, q0y, q1x, q1y)),
            min(pointSegDist2(q0x, q0y, p0x, p0y, p1x, p1y), pointSegDist2(q1x, q1y, p0x, p0y, p1x, p1y)),
        )
    }

    private fun cross(ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float) =
        (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)

    fun segmentsIntersect(
        p0x: Float, p0y: Float, p1x: Float, p1y: Float,
        q0x: Float, q0y: Float, q1x: Float, q1y: Float,
    ): Boolean {
        val d1 = cross(q0x, q0y, q1x, q1y, p0x, p0y)
        val d2 = cross(q0x, q0y, q1x, q1y, p1x, p1y)
        val d3 = cross(p0x, p0y, p1x, p1y, q0x, q0y)
        val d4 = cross(p0x, p0y, p1x, p1y, q1x, q1y)
        return ((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0)) && ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0))
    }

    /** Even-odd point in polygon test. Polygon given as interleaved x,y. */
    fun pointInPolygon(x: Float, y: Float, poly: FloatArray): Boolean {
        val n = poly.size / 2
        if (n < 3) return false
        var inside = false
        var j = n - 1
        for (i in 0 until n) {
            val xi = poly[2 * i]; val yi = poly[2 * i + 1]
            val xj = poly[2 * j]; val yj = poly[2 * j + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
            j = i
        }
        return inside
    }

    /** Shoelace signed area (positive = counter-clockwise in y-up math coordinates). */
    fun signedArea(poly: FloatArray): Float {
        var s = 0f
        val n = poly.size / 2
        var j = n - 1
        for (i in 0 until n) {
            s += poly[2 * j] * poly[2 * i + 1] - poly[2 * i] * poly[2 * j + 1]
            j = i
        }
        return s * 0.5f
    }
}
