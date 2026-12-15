package com.supergalaxynotes.ink.core

import java.util.concurrent.atomic.AtomicLong

/** Pen types. All of them are rendered as pure vector fills (never rasterised). */
enum class BrushType(val id: Int) {
    /** Ballpoint-like: slight pressure response, very stable width. */
    PEN(0),
    /** Fountain pen: strong pressure response plus speed thinning — the "S Pen" feel. */
    FOUNTAIN(1),
    /** Translucent, fixed width, flat feel. */
    HIGHLIGHTER(2),
    /** Thin, very pressure sensitive, slightly translucent. */
    PENCIL(3);

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: PEN
    }
}

/**
 * @param color ARGB color (alpha is honoured; highlighter defaults to ~35% alpha)
 * @param size nominal width in page points at full pressure.
 */
data class Brush(
    val type: BrushType = BrushType.FOUNTAIN,
    val color: Int = 0xFF1A1A1A.toInt(),
    val size: Float = 2.2f,
) {
    val alpha: Int get() = (color ushr 24) and 0xFF

    /** 0 = width ignores pressure, 1 = width fully proportional to pressure. */
    val pressureSensitivity: Float
        get() = when (type) {
            BrushType.PEN -> 0.35f
            BrushType.FOUNTAIN -> 0.75f
            BrushType.HIGHLIGHTER -> 0f
            BrushType.PENCIL -> 0.85f
        }

    /** Amount of thinning when the pen moves fast (in units of "fraction of width" ). */
    val speedThinning: Float
        get() = when (type) {
            BrushType.FOUNTAIN -> 0.25f
            BrushType.PENCIL -> 0.1f
            else -> 0f
        }

    /** Streamline factor (0 = raw, ->1 = very smooth / laggy). */
    val streamline: Float
        get() = when (type) {
            BrushType.HIGHLIGHTER -> 0.5f
            else -> 0.28f
        }
}

/**
 * Immutable list of sampled stylus points. Arrays are never mutated after construction.
 *
 * Coordinates are page points. Pressure 0..1, tilt 0..PI/2 (0 = perpendicular to screen),
 * orientation -PI..PI, time in milliseconds relative to the first point.
 */
class StrokePoints(
    val xs: FloatArray,
    val ys: FloatArray,
    val pressures: FloatArray,
    val tilts: FloatArray,
    val orientations: FloatArray,
    val times: FloatArray,
) {
    init {
        val n = xs.size
        require(ys.size == n && pressures.size == n && tilts.size == n && orientations.size == n && times.size == n)
    }

    val size: Int get() = xs.size

    fun slice(from: Int, toExclusive: Int) = StrokePoints(
        xs.copyOfRange(from, toExclusive), ys.copyOfRange(from, toExclusive),
        pressures.copyOfRange(from, toExclusive), tilts.copyOfRange(from, toExclusive),
        orientations.copyOfRange(from, toExclusive),
        times.copyOfRange(from, toExclusive).also { t -> if (t.isNotEmpty()) { val t0 = t[0]; for (i in t.indices) t[i] -= t0 } },
    )

    fun transformed(m: Affine): StrokePoints {
        val nx = FloatArray(size); val ny = FloatArray(size)
        for (i in 0 until size) {
            nx[i] = m.mapX(xs[i], ys[i]); ny[i] = m.mapY(xs[i], ys[i])
        }
        return StrokePoints(nx, ny, pressures, tilts, orientations, times)
    }

    /** Growable builder used while the pen is down. */
    class Builder(capacity: Int = 128) {
        private var xs = FloatArray(capacity)
        private var ys = FloatArray(capacity)
        private var ps = FloatArray(capacity)
        private var ts = FloatArray(capacity)
        private var os = FloatArray(capacity)
        private var tm = FloatArray(capacity)
        var size = 0; private set
        private var t0Nanos = Long.MIN_VALUE

        fun x(i: Int) = xs[i]
        fun y(i: Int) = ys[i]
        fun pressure(i: Int) = ps[i]
        fun time(i: Int) = tm[i]

        fun add(x: Float, y: Float, pressure: Float, tilt: Float = 0f, orientation: Float = 0f, timeNanos: Long = 0L) {
            if (size == xs.size) grow()
            if (t0Nanos == Long.MIN_VALUE) t0Nanos = timeNanos
            xs[size] = x; ys[size] = y; ps[size] = pressure.coerceIn(0f, 1f)
            ts[size] = tilt; os[size] = orientation
            tm[size] = ((timeNanos - t0Nanos) / 1_000_000.0).toFloat()
            size++
        }

        private fun grow() {
            val n = xs.size * 2
            xs = xs.copyOf(n); ys = ys.copyOf(n); ps = ps.copyOf(n); ts = ts.copyOf(n); os = os.copyOf(n); tm = tm.copyOf(n)
        }

        fun build() = StrokePoints(
            xs.copyOf(size), ys.copyOf(size), ps.copyOf(size), ts.copyOf(size), os.copyOf(size), tm.copyOf(size),
        )
    }
}

/** A finished, immutable ink stroke. Edits always create new Stroke instances (simplifies undo). */
class Stroke(
    val id: Long,
    val brush: Brush,
    val points: StrokePoints,
) {
    @Volatile private var cachedOutline: StrokeOutline? = null

    /** Vector outline (filled sub-polygons). Cached; safe to call from any thread. */
    val outline: StrokeOutline
        get() = cachedOutline ?: StrokeOutliner.outline(brush, points).also { cachedOutline = it }

    val bounds: Box get() = outline.bounds

    fun withBrush(b: Brush) = Stroke(newId(), b, points)

    fun transformed(m: Affine): Stroke {
        val s = m.scaleFactor
        return Stroke(newId(), brush.copy(size = brush.size * s), points.transformed(m))
    }

    companion object {
        private val counter = AtomicLong(System.nanoTime())
        fun newId(): Long = counter.incrementAndGet()
    }
}
