package com.supergalaxynotes.ink.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class InkCoreTest {

    private fun stroke(brush: Brush = Brush(), pts: List<Pair<Float, Float>>, pressure: Float = 0.7f): Stroke {
        val b = StrokePoints.Builder()
        pts.forEachIndexed { i, (x, y) -> b.add(x, y, pressure, 0.3f, 0.1f, i * 4_000_000L) }
        return Stroke(Stroke.newId(), brush, b.build())
    }

    private fun line(x0: Float, y0: Float, x1: Float, y1: Float, n: Int = 40) =
        (0..n).map { x0 + (x1 - x0) * it / n to y0 + (y1 - y0) * it / n }

    /** Non-zero winding number of polygon set at a point (the fill rule renderers use). */
    private fun winding(polys: List<FloatArray>, x: Float, y: Float): Int {
        var w = 0
        for (p in polys) {
            val n = p.size / 2
            for (i in 0 until n) {
                val x0 = p[2 * i]; val y0 = p[2 * i + 1]
                val j = (i + 1) % n
                val x1 = p[2 * j]; val y1 = p[2 * j + 1]
                if (y0 <= y) {
                    if (y1 > y && (x1 - x0) * (y - y0) - (x - x0) * (y1 - y0) > 0) w++
                } else if (y1 <= y && (x1 - x0) * (y - y0) - (x - x0) * (y1 - y0) < 0) w--
            }
        }
        return w
    }

    @Test fun straightLineOutlineCoversCentreAndNotFarAway() {
        val s = stroke(pts = line(10f, 10f, 110f, 10f))
        val o = s.outline
        assertTrue(o.polygons.isNotEmpty())
        for (x in listOf(10f, 30f, 60f, 109f)) assertTrue(winding(o.polygons, x, 10f) != 0, "centre at $x not filled")
        assertEquals(0, winding(o.polygons, 60f, 20f))
        assertEquals(0, winding(o.polygons, 60f, 0f))
        assertTrue(o.bounds.width in 100f..104f, "bounds ${o.bounds}")
    }

    @Test fun allPiecesShareOrientation() {
        // zig-zag with sharp corners forces several pieces
        val pts = ArrayList<Pair<Float, Float>>()
        for (k in 0 until 6) pts += line(k * 10f, if (k % 2 == 0) 0f else 20f, (k + 1) * 10f, if (k % 2 == 0) 20f else 0f, 10)
        val o = stroke(pts = pts).outline
        assertTrue(o.polygons.size > 1, "expected split pieces")
        val signs = o.polygons.map { StrokeOutliner.orientationSign(it) }.filter { it != 0 }.toSet()
        assertEquals(1, signs.size, "mixed orientations $signs")
        // corners are covered (round joins)
        assertTrue(winding(o.polygons, 10f, 20f) != 0)
        assertTrue(winding(o.polygons, 20f, 0f) != 0)
    }

    @Test fun tightLoopHasNoHolesInInk() {
        // small circle of radius 1.5pt with a 3pt pen -> the inside must be fully inked
        val pts = (0..200).map { val a = it / 200.0 * 2 * PI; (50 + 1.5 * cos(a)).toFloat() to (50 + 1.5 * sin(a)).toFloat() }
        val o = stroke(Brush(BrushType.PEN, size = 3f), pts, pressure = 1f).outline
        for (k in 0 until 16) {
            val a = k / 16.0 * 2 * PI
            val x = (50 + 1.5 * cos(a)).toFloat(); val y = (50 + 1.5 * sin(a)).toFloat()
            assertTrue(winding(o.polygons, x, y) != 0, "hole on loop at $k")
        }
    }

    @Test fun dotIsCircle() {
        val o = stroke(pts = listOf(5f to 5f)).outline
        assertEquals(1, o.polygons.size)
        assertTrue(winding(o.polygons, 5f, 5f) != 0)
    }

    @Test fun pressureChangesWidthForFountainButNotHighlighter() {
        val light = stroke(Brush(BrushType.FOUNTAIN, size = 4f), line(0f, 0f, 100f, 0f), 0.1f).bounds.height
        val heavy = stroke(Brush(BrushType.FOUNTAIN, size = 4f), line(0f, 0f, 100f, 0f), 1f).bounds.height
        assertTrue(heavy > light * 1.8f, "light=$light heavy=$heavy")
        val hl1 = stroke(Brush(BrushType.HIGHLIGHTER, size = 12f), line(0f, 0f, 100f, 0f), 0.1f).bounds.height
        val hl2 = stroke(Brush(BrushType.HIGHLIGHTER, size = 12f), line(0f, 0f, 100f, 0f), 1f).bounds.height
        assertEquals(hl1, hl2, 0.01f)
    }

    @Test fun strokeEraserRemovesOnlyTouched() {
        val a = stroke(pts = line(0f, 0f, 100f, 0f))
        val b = stroke(pts = line(0f, 50f, 100f, 50f))
        val r = InkOps.eraseStrokes(listOf(a, b), 50f, -5f, 50f, 5f, 2f)
        assertEquals(listOf(a.id), r.removed.map { it.id })
    }

    @Test fun partialEraserSplitsStroke() {
        val a = stroke(pts = line(0f, 0f, 100f, 0f, 100))
        val r = InkOps.erasePartial(listOf(a), 50f, -10f, 50f, 10f, 3f)
        assertEquals(1, r.removed.size)
        assertEquals(2, r.added.size)
        assertTrue(r.added.all { s -> (0 until s.points.size).none { s.points.xs[it] in 47.5f..52.5f } })
    }

    @Test fun partialEraserIgnoresMiss() {
        val a = stroke(pts = line(0f, 0f, 100f, 0f, 100))
        assertTrue(InkOps.erasePartial(listOf(a), 50f, 30f, 60f, 30f, 3f).isEmpty)
    }

    @Test fun lassoSelectsInside() {
        val inside = stroke(pts = line(10f, 10f, 20f, 20f))
        val outside = stroke(pts = line(80f, 80f, 90f, 90f))
        val lasso = floatArrayOf(0f, 0f, 40f, 0f, 40f, 40f, 0f, 40f)
        assertEquals(listOf(inside.id), InkOps.lassoSelect(listOf(inside, outside), lasso).map { it.id })
    }

    @Test fun transformScalesWidth() {
        val s = stroke(pts = line(0f, 0f, 10f, 0f))
        val t = s.transformed(Affine.scale(2f))
        assertEquals(s.brush.size * 2, t.brush.size, 1e-4f)
        assertEquals(20f, t.points.xs.last(), 1e-4f)
    }

    @Test fun affineInverse() {
        val m = Affine.rotate(0.7f, 3f, 4f).concat(Affine.scale(2f, 3f)).concat(Affine.translate(5f, -2f))
        val p = m.invert().concat(m)
        assertEquals(7f, p.mapX(7f, 9f), 1e-3f)
        assertEquals(9f, p.mapY(7f, 9f), 1e-3f)
    }

    @Test fun undoRedo() {
        val nb = Notebook.blank("t")
        val page = nb.pages[0]
        val h = EditHistory(nb)
        val a = stroke(pts = line(0f, 0f, 10f, 0f)); val b = stroke(pts = line(0f, 5f, 10f, 5f))
        h.addStroke(page, a); h.addStroke(page, b)
        val moved = InkOps.transform(listOf(a), Affine.translate(5f, 5f))
        h.replace(page, moved.removed, moved.added)
        assertEquals(2, page.strokes.size)
        assertFalse(page.strokes.any { it.id == a.id })
        h.undo()
        assertEquals(listOf(a.id, b.id), page.strokes.map { it.id })
        h.redo()
        assertEquals(2, page.strokes.size)
        h.undo(); h.undo(); h.undo()
        assertTrue(page.strokes.isEmpty())
        assertFalse(h.canUndo)
        h.insertPage(1, Page(width = 10f, height = 10f, background = PageBackground.Template(TemplateKind.GRID)))
        assertEquals(2, nb.pages.size)
        h.undo()
        assertEquals(1, nb.pages.size)
    }

    @Test fun mergedEraseIsOneUndoStep() {
        val nb = Notebook.blank("t")
        val page = nb.pages[0]
        val h = EditHistory(nb)
        val a = stroke(pts = line(0f, 0f, 100f, 0f, 100))
        h.addStroke(page, a)
        val key = Any()
        for (x in listOf(20f, 50f, 80f)) {
            val r = InkOps.erasePartial(page.strokes, x, -5f, x, 5f, 2f)
            h.replace(page, r.removed, r.added, key)
        }
        assertEquals(4, page.strokes.size)
        h.undo()
        assertEquals(listOf(a.id), page.strokes.map { it.id })
        h.redo()
        assertEquals(4, page.strokes.size)
    }

    @Test fun codecRoundTrip() {
        val s = stroke(Brush(BrushType.HIGHLIGHTER, 0x59FFEB3B, 12f), line(1f, 2f, 30f, 40f))
        val bos = ByteArrayOutputStream()
        NotebookCodec.writeStrokes(listOf(s), bos)
        val back = NotebookCodec.readStrokes(ByteArrayInputStream(bos.toByteArray())).single()
        assertEquals(s.id, back.id)
        assertEquals(s.brush, back.brush)
        assertTrue(s.points.xs.contentEquals(back.points.xs))
        assertEquals(s.points.pressures[3], back.points.pressures[3], 1e-4f)
        assertEquals(s.points.tilts[3], back.points.tilts[3], 1e-4f)
        assertEquals(s.points.orientations[3], back.points.orientations[3], 1e-3f)
    }

    @Test fun storeSavesOnlyDirtyPagesAndReloads() {
        val dir = Files.createTempDirectory("sgn").toFile()
        val store = NotebookStore(dir)
        val nb = Notebook.blank("Physics", pageCount = 3)
        nb.sourcePdf = null
        val h = EditHistory(nb)
        h.addStroke(nb.pages[1], stroke(pts = line(0f, 0f, 10f, 10f)))
        store.save(nb)
        val reloaded = store.load(nb.id)
        assertEquals("Physics", reloaded.title)
        assertEquals(3, reloaded.pages.size)
        assertEquals(1, reloaded.pages[1].strokes.size)
        assertEquals(nb.pages.map { it.id }, reloaded.pages.map { it.id })
        assertEquals(listOf(nb.id), store.listMeta().map { it.id })
        h.deletePage(0)
        store.save(nb)
        assertEquals(2, store.load(nb.id).pages.size)
        assertEquals(2, java.io.File(store.dirOf(nb.id), "pages").listFiles()!!.size)
        dir.deleteRecursively()
    }

    @Test fun shaperIsCausalSoWetInkMatchesFinal() {
        val brush = Brush(BrushType.FOUNTAIN, size = 3f)
        val pts = line(0f, 0f, 50f, 30f, 60)
        val live = StrokeShaper(brush)
        val countsDuring = ArrayList<Int>()
        pts.forEachIndexed { i, (x, y) -> live.add(x, y, 0.6f, i * 4f); countsDuring += live.samples.size }
        val snapshot = (0 until live.samples.size).map { Triple(live.samples.xs[it], live.samples.ys[it], live.samples.rs[it]) }
        live.finish()
        // finishing only appends; existing samples are never changed
        for (i in snapshot.indices) {
            assertEquals(snapshot[i].first, live.samples.xs[i]); assertEquals(snapshot[i].third, live.samples.rs[i])
        }
    }

    @Test fun templates() {
        val p = Page(width = 595f, height = 842f, background = PageBackground.Template(TemplateKind.RULED))
        assertTrue(TemplateGeometry.build(p).lines.size > 20)
        val d = Page(width = 100f, height = 100f, background = PageBackground.Template(TemplateKind.DOTTED, spacing = 10f))
        assertEquals(81, TemplateGeometry.build(d).dots.size)
    }
}
