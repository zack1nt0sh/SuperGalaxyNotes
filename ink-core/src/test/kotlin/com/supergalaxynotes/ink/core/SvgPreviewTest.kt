package com.supergalaxynotes.ink.core

import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.cos
import kotlin.test.Test

/** Writes build/preview/strokes.svg — a visual sanity check of the vector outlines. */
class SvgPreviewTest {
    @Test fun writePreview() {
        val strokes = ArrayList<Stroke>()
        fun add(brush: Brush, f: (Float) -> Pair<Float, Float>, p: (Float) -> Float, n: Int = 240) {
            val b = StrokePoints.Builder()
            for (i in 0..n) { val t = i / n.toFloat(); val (x, y) = f(t); b.add(x, y, p(t), 0f, 0f, i * 4_166_666L) }
            strokes += Stroke(Stroke.newId(), brush, b.build())
        }
        // cursive-like loops with a fountain pen
        add(Brush(BrushType.FOUNTAIN, 0xFF1A1A1A.toInt(), 3f), { t -> (20 + t * 200f + 12 * cos(t * 30f)) to (40 + 14 * sin(t * 30f)) }, { t -> 0.3f + 0.7f * sin(t * PI.toFloat()) })
        add(Brush(BrushType.PEN, 0xFF1565C0.toInt(), 2f), { t -> (20 + t * 200f) to (90 + 20 * sin(t * 12f)) }, { 0.8f })
        add(Brush(BrushType.HIGHLIGHTER, 0x66FFEB3B, 14f), { t -> (20 + t * 200f) to 130f + 3 * sin(t * 6f) }, { 1f })
        add(Brush(BrushType.PENCIL, 0xE0444444.toInt(), 1.6f), { t -> (20 + 40 * cos(t * 12f)) + t * 160 to (180 + 25 * sin(t * 12f)) }, { t -> t })
        // zig-zag sharp corners
        add(Brush(BrushType.FOUNTAIN, 0xFFC62828.toInt(), 4f), { t -> (20 + t * 200f) to (240 + if (((t * 10).toInt()) % 2 == 0) (t * 10 % 1) * 30 else 30 - (t * 10 % 1) * 30) }, { 0.9f })
        val sb = StringBuilder("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 240 280" width="960" height="1120"><rect width="240" height="280" fill="white"/>""")
        for (s in strokes) {
            val c = s.brush.color
            val rgb = String.format("#%06X", c and 0xFFFFFF)
            val a = ((c ushr 24) and 0xFF) / 255f
            sb.append("<path fill-rule=\"nonzero\" fill=\"$rgb\" fill-opacity=\"$a\" d=\"")
            for (poly in s.outline.polygons) {
                sb.append("M${poly[0]},${poly[1]}")
                var i = 2
                while (i < poly.size) { sb.append("L${poly[i]},${poly[i + 1]}"); i += 2 }
                sb.append("Z")
            }
            sb.append("\"/>")
        }
        sb.append("</svg>")
        File("build/preview").mkdirs()
        File("build/preview/strokes.svg").writeText(sb.toString())
    }
}
