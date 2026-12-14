package com.supergalaxynotes.ink.android

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.view.PointerIcon
import android.graphics.RectF
import android.graphics.RenderNode
import android.os.Build
import android.os.SystemClock
import android.util.TypedValue
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.View
import android.widget.OverScroller
import androidx.input.motionprediction.MotionEventPredictor
import com.supergalaxynotes.ink.core.Affine
import com.supergalaxynotes.ink.core.Box
import com.supergalaxynotes.ink.core.Brush
import com.supergalaxynotes.ink.core.EditHistory
import com.supergalaxynotes.ink.core.InkOps
import com.supergalaxynotes.ink.core.Notebook
import com.supergalaxynotes.ink.core.Page
import com.supergalaxynotes.ink.core.PageBackground
import com.supergalaxynotes.ink.core.ShapedSamples
import com.supergalaxynotes.ink.core.Stroke
import com.supergalaxynotes.ink.core.StrokeOutliner
import com.supergalaxynotes.ink.core.StrokePoints
import com.supergalaxynotes.ink.core.StrokeShaper
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Editing tool. */
sealed interface InkTool {
    data class Pen(val brush: Brush) : InkTool
    data class Eraser(val partial: Boolean = true, val radiusDp: Float = 12f) : InkTool
    data object Lasso : InkTool
}

/**
 * Continuous vertical page canvas: zoom/pan with fingers, write with the S Pen.
 *
 * Committed ink is rendered as vector paths through per-page [RenderNode] display lists (re-rasterised
 * at every zoom level → never blurry). Wet ink goes through [WetInkLayer] (front buffer) when possible.
 */
@SuppressLint("ViewConstructor")
class InkCanvasView(context: Context, private val wet: WetInkLayer?) : View(context) {

    interface Listener {
        fun onPageChanged(index: Int, count: Int) {}
        fun onSelectionChanged(count: Int) {}
        fun onStylusDetected() {}
        fun onViewportChanged() {}
    }

    var listener: Listener? = null

    // ---------------------------------------------------------------- document
    var notebook: Notebook? = null; private set
    private var history: EditHistory? = null
    private var pdf: PdfPageSource? = null
    private val historyListener: () -> Unit = { selection = null; listener?.onSelectionChanged(0); invalidate() }

    fun setDocument(nb: Notebook?, h: EditHistory?, pdfSource: PdfPageSource?) {
        history?.removeListener(historyListener)
        notebook = nb; history = h; pdf = pdfSource
        h?.addListener(historyListener)
        pdfSource?.onUpdated = { invalidate() }
        selection = null
        nodes.clear()
        needsFit = true
        requestLayout(); invalidate()
    }

    // ---------------------------------------------------------------- settings
    var tool: InkTool = InkTool.Pen(Brush())
        set(v) { if (field == v) return; field = v; if (v !is InkTool.Lasso) clearSelection(); invalidate() }

    /** When false (default once a stylus is seen) fingers only scroll / zoom. */
    var fingerDraws: Boolean = true

    /** What the S Pen side button does while held. */
    var sideButtonErases: Boolean = true

    // ---------------------------------------------------------------- layout & viewport
    private val dp = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 1f, resources.displayMetrics)
    private val pageGap = 18f // points
    private val docMargin = 18f
    private var pageTops = FloatArray(0)
    private var pageLefts = FloatArray(0)
    private var docWidth = 0f
    private var docHeight = 0f

    /** screen = doc * zoom + (tx, ty) */
    var zoom = 1f; private set
    private var tx = 0f
    private var ty = 0f
    private var needsFit = true
    private var fitZoom = 1f

    private fun relayout() {
        val nb = notebook ?: run { pageTops = FloatArray(0); return }
        val n = nb.pages.size
        if (pageTops.size != n) { pageTops = FloatArray(n); pageLefts = FloatArray(n) }
        var maxW = 0f
        for (p in nb.pages) maxW = max(maxW, p.width)
        docWidth = maxW + docMargin * 2
        var y = docMargin
        for (i in 0 until n) {
            val p = nb.pages[i]
            pageTops[i] = y
            pageLefts[i] = (docWidth - p.width) / 2f
            y += p.height + pageGap
        }
        docHeight = y - pageGap + docMargin
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldw == 0) needsFit = true else {
            // keep the same relative position (rotation / Fold unfold / multi-window resize)
            relayout()
            val newFit = w / max(docWidth, 1f)
            val ratio = if (fitZoom > 0) zoom / fitZoom else 1f
            val centerDocY = (oldh / 2f - ty) / zoom
            fitZoom = newFit
            zoom = newFit * ratio
            ty = h / 2f - centerDocY * zoom
            clampViewport()
        }
    }

    private fun fitWidthNow() {
        relayout()
        if (width == 0 || docWidth <= 0f) return
        fitZoom = width / docWidth
        zoom = fitZoom
        tx = 0f
        ty = 0f
        needsFit = false
        clampViewport()
    }

    fun fitWidth() { val page = currentPage(); fitWidthNow(); scrollToPage(page); invalidate() }

    private fun clampViewport() {
        val contentW = docWidth * zoom
        tx = if (contentW <= width) (width - contentW) / 2f else tx.coerceIn(width - contentW, 0f)
        val contentH = docHeight * zoom
        ty = if (contentH <= height) 0f else ty.coerceIn(height - contentH, 0f)
    }

    fun scrollToPage(index: Int) {
        relayout()
        if (index !in pageTops.indices) return
        ty = -(pageTops[index] - docMargin / 2) * zoom
        clampViewport(); notifyPage(); invalidate()
    }

    data class ViewState(val zoomOverFit: Float, val docX: Float, val docY: Float)

    fun viewState(): ViewState = ViewState(if (fitZoom > 0) zoom / fitZoom else 1f, (-tx) / zoom, (-ty) / zoom)

    private var pendingState: ViewState? = null
    fun restoreViewState(s: ViewState) {
        if (width == 0) { pendingState = s; return }
        fitWidthNow()
        zoom = fitZoom * s.zoomOverFit
        tx = -s.docX * zoom; ty = -s.docY * zoom
        clampViewport(); invalidate()
    }

    fun currentPage(): Int {
        if (pageTops.isEmpty()) return 0
        val centerDoc = (height / 2f - ty) / zoom
        var idx = 0
        for (i in pageTops.indices) if (pageTops[i] <= centerDoc) idx = i
        return idx
    }

    private var lastNotifiedPage = -1
    private var lastNotifiedCount = -1
    private fun notifyPage() {
        val c = currentPage(); val n = notebook?.pages?.size ?: 0
        if (c != lastNotifiedPage || n != lastNotifiedCount) {
            lastNotifiedPage = c; lastNotifiedCount = n
            listener?.onPageChanged(c, n)
        }
        listener?.onViewportChanged()
    }

    private fun pageAt(sx: Float, sy: Float, slackPt: Float = 0f): Int {
        val nb = notebook ?: return -1
        val dx = (sx - tx) / zoom; val dy = (sy - ty) / zoom
        for (i in pageTops.indices) {
            val p = nb.pages[i]
            if (dx >= pageLefts[i] - slackPt && dx <= pageLefts[i] + p.width + slackPt &&
                dy >= pageTops[i] - slackPt && dy <= pageTops[i] + p.height + slackPt) return i
        }
        return -1
    }

    private fun toPageX(i: Int, sx: Float) = (sx - tx) / zoom - pageLefts[i]
    private fun toPageY(i: Int, sy: Float) = (sy - ty) / zoom - pageTops[i]
    private fun pageScreenX(i: Int) = tx + pageLefts[i] * zoom
    private fun pageScreenY(i: Int) = ty + pageTops[i] * zoom

    // ---------------------------------------------------------------- input state
    private var stylusDown = false
    private var stylusHovering = false
    private var lastStylusTime = 0L
    private var seenStylus = false
    private val palmMajorPx = resources.displayMetrics.xdpi / 2.54f * 1.2f // ~1.2 cm contact = palm

    private var predictor: MotionEventPredictor? = null

    private enum class Gesture { NONE, INK, ERASE, LASSO, MOVE_SELECTION, SCALE_SELECTION, NAVIGATE, IGNORED }
    private var gesture = Gesture.NONE

    // pen
    private var penPage = -1
    private var penBrush: Brush? = null
    private var penPoints: StrokePoints.Builder? = null
    private var penShaper: StrokeShaper? = null
    private var useFrontBuffer = false
    private var predictedTail: List<FloatArray>? = null

    // eraser
    private var eraseKey: Any? = null
    private var eraseLastX = 0f
    private var eraseLastY = 0f
    private var eraserScreenX = -1f
    private var eraserScreenY = -1f

    // lasso & selection
    private val lassoPts = ArrayList<Float>()
    private class Selection(val pageIndex: Int, val strokes: List<Stroke>) {
        val bounds: Box = InkOps.boundsOf(strokes).inset(4f)
        val ids: Set<Long> = strokes.mapTo(HashSet()) { it.id }
    }
    private var selection: Selection? = null
    private var preview: Affine = Affine.IDENTITY
    private var dragStartX = 0f
    private var dragStartY = 0f

    // hover
    private var hoverX = -1f
    private var hoverY = -1f

    // navigation
    private val scroller = OverScroller(context)
    private var velocity: VelocityTracker? = null
    private var lastFocusX = 0f
    private var lastFocusY = 0f
    private var navPointerCount = 0
    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val newZoom = (zoom * d.scaleFactor).coerceIn(fitZoom * 0.5f, fitZoom * 12f)
            val f = newZoom / zoom
            tx = d.focusX - (d.focusX - tx) * f
            ty = d.focusY - (d.focusY - ty) * f
            zoom = newZoom
            clampViewport(); notifyPage(); invalidate()
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    private fun now() = SystemClock.uptimeMillis()
    private fun penNearby() = stylusDown || stylusHovering || now() - lastStylusTime < 350

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (notebook == null) return false
        val (action, sideButton) = StylusSupport.normalizeAction(ev)
        val idx = ev.actionIndex
        val isStylus = StylusSupport.isStylus(ev, 0) || (gesture == Gesture.INK || gesture == Gesture.ERASE || gesture == Gesture.LASSO) && stylusDown

        if (isStylus) {
            if (!seenStylus) { seenStylus = true; listener?.onStylusDetected() }
            lastStylusTime = now()
            // a pen landing during finger navigation takes over
            if (gesture == Gesture.NAVIGATE && action == MotionEvent.ACTION_DOWN) endNavigation(false)
            return handleStylus(ev, action, sideButton)
        }

        // ---- fingers
        if (action == MotionEvent.ACTION_DOWN) {
            val palm = ev.getTouchMajor(idx) > palmMajorPx
            gesture = if (penNearby() || palm) Gesture.IGNORED else Gesture.NONE
        }
        if (gesture == Gesture.IGNORED) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) gesture = Gesture.NONE
            return true
        }
        if ((ev.flags and MotionEvent.FLAG_CANCELED) != 0 || action == MotionEvent.ACTION_CANCEL) {
            cancelCurrentGesture(); return true
        }
        val fingerTool = fingerDraws && ev.pointerCount == 1 && gesture != Gesture.NAVIGATE
        if (fingerTool && (gesture == Gesture.NONE || gesture == Gesture.INK || gesture == Gesture.ERASE ||
                gesture == Gesture.LASSO || gesture == Gesture.MOVE_SELECTION || gesture == Gesture.SCALE_SELECTION)) {
            return handleTool(ev, action, eraserOverride = false, isFinger = true)
        }
        // second finger while finger-drawing: abandon the stroke and navigate instead
        if (gesture == Gesture.INK || gesture == Gesture.ERASE || gesture == Gesture.LASSO) cancelCurrentGesture()
        if (gesture == Gesture.NONE && action == MotionEvent.ACTION_DOWN && selection != null && !fingerDraws) {
            // fingers can move a selection
            val s = selection!!
            val i = s.pageIndex
            if (s.bounds.contains(toPageX(i, ev.x), toPageY(i, ev.y))) return handleTool(ev, action, false, isFinger = true)
        }
        if (gesture == Gesture.MOVE_SELECTION || gesture == Gesture.SCALE_SELECTION) return handleTool(ev, action, false, isFinger = true)
        return handleNavigation(ev, action)
    }

    private fun handleStylus(ev: MotionEvent, action: Int, sideButton: Boolean): Boolean {
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                stylusDown = true
                requestUnbufferedDispatch(ev)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> stylusDown = false
        }
        if ((ev.flags and MotionEvent.FLAG_CANCELED) != 0) { stylusDown = false; cancelCurrentGesture(); return true }
        val eraser = StylusSupport.isEraserTip(ev) || (sideButton && sideButtonErases)
        return handleTool(ev, action, eraserOverride = eraser, isFinger = false)
    }

    private fun handleTool(ev: MotionEvent, action: Int, eraserOverride: Boolean, isFinger: Boolean): Boolean {
        when (action) {
            MotionEvent.ACTION_DOWN -> beginTool(ev, eraserOverride, isFinger)
            MotionEvent.ACTION_MOVE -> moveTool(ev)
            MotionEvent.ACTION_UP -> { moveTool(ev); endTool() }
            MotionEvent.ACTION_CANCEL -> cancelCurrentGesture()
            MotionEvent.ACTION_POINTER_DOWN -> if (isFinger) { cancelCurrentGesture(); return handleNavigation(ev, action) }
        }
        return true
    }

    private fun beginTool(ev: MotionEvent, eraserOverride: Boolean, isFinger: Boolean) {
        scroller.forceFinished(true)
        val t = if (eraserOverride) (tool as? InkTool.Eraser ?: InkTool.Eraser()) else tool
        // selection manipulation has priority
        selection?.let { s ->
            val i = s.pageIndex
            val px = toPageX(i, ev.x); val py = toPageY(i, ev.y)
            val handle = 18f * dp / zoom
            if (abs(px - s.bounds.right) < handle && abs(py - s.bounds.bottom) < handle) {
                gesture = Gesture.SCALE_SELECTION; dragStartX = px; dragStartY = py; preview = Affine.IDENTITY; invalidateNode(i); return
            }
            if (s.bounds.contains(px, py)) {
                gesture = Gesture.MOVE_SELECTION; dragStartX = px; dragStartY = py; preview = Affine.IDENTITY; invalidateNode(i); return
            }
            clearSelection()
            if (t is InkTool.Lasso || isFinger) { /* fall through to start a new lasso */ }
        }
        // erasing / lassoing may start in the margin around a page; ink must start on the paper
        val page = pageAt(ev.x, ev.y, slackPt = if (t is InkTool.Pen) 4f else 40f)
        if (page < 0) { gesture = Gesture.IGNORED; return }
        when (t) {
            is InkTool.Pen -> {
                gesture = Gesture.INK
                penPage = page
                penBrush = t.brush
                penPoints = StrokePoints.Builder()
                penShaper = StrokeShaper(t.brush)
                useFrontBuffer = wet != null && wet.isReady && t.brush.alpha == 255
                predictor = if (!useFrontBuffer) (predictor ?: MotionEventPredictor.newInstance(this)) else null
                predictedTail = null
                addPenSamples(ev, isFinger)
            }
            is InkTool.Eraser -> {
                gesture = Gesture.ERASE
                penPage = page
                eraseKey = Any()
                eraseLastX = toPageX(page, ev.x); eraseLastY = toPageY(page, ev.y)
                eraserScreenX = ev.x; eraserScreenY = ev.y
                eraseTo(eraseLastX, eraseLastY, t)
            }
            InkTool.Lasso -> {
                gesture = Gesture.LASSO
                penPage = page
                lassoPts.clear()
                lassoPts += toPageX(page, ev.x); lassoPts += toPageY(page, ev.y)
                invalidate()
            }
        }
    }

    private fun moveTool(ev: MotionEvent) {
        when (gesture) {
            Gesture.INK -> addPenSamples(ev, isFinger = !StylusSupport.isStylus(ev))
            Gesture.ERASE -> {
                val t = tool as? InkTool.Eraser ?: InkTool.Eraser()
                for (h in 0 until ev.historySize) {
                    val x = toPageX(penPage, ev.getHistoricalX(0, h)); val y = toPageY(penPage, ev.getHistoricalY(0, h))
                    eraseTo(x, y, t)
                }
                eraseTo(toPageX(penPage, ev.x), toPageY(penPage, ev.y), t)
                eraserScreenX = ev.x; eraserScreenY = ev.y
                invalidate()
            }
            Gesture.LASSO -> {
                for (h in 0 until ev.historySize) {
                    lassoPts += toPageX(penPage, ev.getHistoricalX(0, h)); lassoPts += toPageY(penPage, ev.getHistoricalY(0, h))
                }
                lassoPts += toPageX(penPage, ev.x); lassoPts += toPageY(penPage, ev.y)
                invalidate()
            }
            Gesture.MOVE_SELECTION -> {
                val s = selection ?: return
                preview = Affine.translate(toPageX(s.pageIndex, ev.x) - dragStartX, toPageY(s.pageIndex, ev.y) - dragStartY)
                invalidate()
            }
            Gesture.SCALE_SELECTION -> {
                val s = selection ?: return
                val b = s.bounds
                val px = toPageX(s.pageIndex, ev.x); val py = toPageY(s.pageIndex, ev.y)
                val f = max((px - b.left) / max(b.width, 1f), (py - b.top) / max(b.height, 1f)).coerceIn(0.1f, 10f)
                preview = Affine.scale(f, f, b.left, b.top)
                invalidate()
            }
            else -> {}
        }
    }

    private fun endTool() {
        when (gesture) {
            Gesture.INK -> commitStroke()
            Gesture.ERASE -> { eraseKey = null; eraserScreenX = -1f; invalidate() }
            Gesture.LASSO -> {
                val nb = notebook
                if (nb != null && penPage in nb.pages.indices && lassoPts.size >= 6) {
                    val sel = InkOps.lassoSelect(nb.pages[penPage].strokes, lassoPts.toFloatArray())
                    selection = if (sel.isEmpty()) null else Selection(penPage, sel)
                    listener?.onSelectionChanged(sel.size)
                    invalidateNode(penPage)
                }
                lassoPts.clear(); invalidate()
            }
            Gesture.MOVE_SELECTION, Gesture.SCALE_SELECTION -> applySelectionTransform(preview)
            else -> {}
        }
        gesture = Gesture.NONE
    }

    private fun cancelCurrentGesture() {
        when (gesture) {
            Gesture.INK -> { penPoints = null; penShaper = null; predictedTail = null; if (useFrontBuffer) wet?.cancel() }
            Gesture.LASSO -> lassoPts.clear()
            Gesture.MOVE_SELECTION, Gesture.SCALE_SELECTION -> preview = Affine.IDENTITY
            Gesture.ERASE -> { eraseKey = null; eraserScreenX = -1f }
            Gesture.NAVIGATE -> endNavigation(false)
            else -> {}
        }
        gesture = Gesture.NONE
        invalidate()
    }

    // ---------------------------------------------------------------- pen
    private fun eventTimeNanos(ev: MotionEvent): Long =
        if (Build.VERSION.SDK_INT >= 34) ev.eventTimeNanos else ev.eventTime * 1_000_000L

    private fun historicalTimeNanos(ev: MotionEvent, h: Int): Long =
        if (Build.VERSION.SDK_INT >= 34) ev.getHistoricalEventTimeNanos(h) else ev.getHistoricalEventTime(h) * 1_000_000L

    private fun addPenSamples(ev: MotionEvent, isFinger: Boolean) {
        val b = penPoints ?: return
        val shaper = penShaper ?: return
        val before = shaper.samples.size
        fun add(x: Float, y: Float, p: Float, tilt: Float, orient: Float, tNanos: Long) {
            val px = toPageX(penPage, x); val py = toPageY(penPage, y)
            val pressure = if (isFinger) 0.55f else p
            b.add(px, py, pressure, tilt, orient, tNanos)
            shaper.add(px, py, pressure, b.time(b.size - 1))
        }
        for (h in 0 until ev.historySize) {
            add(ev.getHistoricalX(0, h), ev.getHistoricalY(0, h), ev.getHistoricalPressure(0, h),
                ev.getHistoricalAxisValue(MotionEvent.AXIS_TILT, 0, h), ev.getHistoricalOrientation(0, h), historicalTimeNanos(ev, h))
        }
        add(ev.x, ev.y, ev.pressure, ev.getAxisValue(MotionEvent.AXIS_TILT), ev.orientation, eventTimeNanos(ev))
        val after = shaper.samples.size
        if (useFrontBuffer) {
            if (after > before) {
                val from = max(0, before - 1)
                val o = StrokeOutliner.outline(shaper.samples, from, after)
                val segment = WetInkLayer.Segment(o.polygons.map { toScreen(penPage, it) }, penBrush!!.color)
                if (!wet!!.draw(segment)) { useFrontBuffer = false; invalidate() }
            }
        } else {
            predictor?.let { pr ->
                pr.record(ev)
                predictedTail = pr.predict()?.let { pe ->
                    val s = shaper.samples
                    if (s.size == 0) return@let null
                    val tail = ShapedSamples(2)
                    val li = s.size - 1
                    tail.add(s.xs[li], s.ys[li], s.rs[li])
                    tail.add(toPageX(penPage, pe.x), toPageY(penPage, pe.y), s.rs[li])
                    pe.recycle()
                    StrokeOutliner.outline(tail, 0, 2).polygons
                }
            }
            invalidate()
        }
    }

    private fun toScreen(page: Int, poly: FloatArray): FloatArray {
        val ox = pageScreenX(page); val oy = pageScreenY(page)
        val out = FloatArray(poly.size)
        var i = 0
        while (i < poly.size) { out[i] = poly[i] * zoom + ox; out[i + 1] = poly[i + 1] * zoom + oy; i += 2 }
        return out
    }

    private fun commitStroke() {
        val nb = notebook; val h = history; val b = penPoints; val brush = penBrush
        penPoints = null; penShaper = null; predictedTail = null
        if (nb == null || h == null || b == null || brush == null || b.size == 0 || penPage !in nb.pages.indices) {
            if (useFrontBuffer) wet?.cancel(); return
        }
        val stroke = Stroke(Stroke.newId(), brush, b.build())
        stroke.outline // compute now (cheap) so the next frame doesn't stall
        h.addStroke(nb.pages[penPage], stroke)
        invalidateNode(penPage)
        invalidate()
        if (useFrontBuffer) clearWetAfterNextFrame()
    }

    private fun clearWetAfterNextFrame() {
        val w = wet ?: return
        // Wait until the frame containing the committed stroke is on screen, then drop the wet copy.
        val vto = viewTreeObserver
        var done = false
        val cb = Runnable { if (!done) { done = true; post { w.clear() } } }
        vto.registerFrameCommitCallback(cb)
        postDelayed(cb, 100) // safety net
    }

    // ---------------------------------------------------------------- eraser
    private fun eraseTo(x: Float, y: Float, t: InkTool.Eraser) {
        val nb = notebook ?: return; val h = history ?: return
        val page = nb.pages.getOrNull(penPage) ?: return
        val r = t.radiusDp * dp / zoom
        val rep = if (t.partial) InkOps.erasePartial(page.strokes, eraseLastX, eraseLastY, x, y, r)
                  else InkOps.eraseStrokes(page.strokes, eraseLastX, eraseLastY, x, y, r)
        if (!rep.isEmpty) { h.replace(page, rep.removed, rep.added, eraseKey); invalidateNode(penPage) }
        eraseLastX = x; eraseLastY = y
    }

    // ---------------------------------------------------------------- selection API
    val hasSelection get() = selection != null

    fun clearSelection() {
        val s = selection ?: return
        selection = null
        invalidateNode(s.pageIndex)
        listener?.onSelectionChanged(0)
        invalidate()
    }

    private fun applySelectionTransform(m: Affine) {
        val s = selection ?: return
        preview = Affine.IDENTITY
        if (m.isIdentity) { invalidateNode(s.pageIndex); invalidate(); return }
        val page = notebook?.pages?.getOrNull(s.pageIndex) ?: return
        val rep = InkOps.transform(s.strokes, m)
        history?.replace(page, rep.removed, rep.added)
        selection = Selection(s.pageIndex, rep.added)
        listener?.onSelectionChanged(rep.added.size)
        invalidateNode(s.pageIndex); invalidate()
    }

    fun deleteSelection() {
        val s = selection ?: return
        val page = notebook?.pages?.getOrNull(s.pageIndex) ?: return
        selection = null
        history?.replace(page, s.strokes, emptyList())
        listener?.onSelectionChanged(0)
        invalidateNode(s.pageIndex); invalidate()
    }

    fun recolorSelection(color: Int) {
        val s = selection ?: return
        val page = notebook?.pages?.getOrNull(s.pageIndex) ?: return
        val rep = InkOps.recolor(s.strokes, color)
        history?.replace(page, rep.removed, rep.added)
        selection = Selection(s.pageIndex, rep.added)
        invalidateNode(s.pageIndex); invalidate()
    }

    fun duplicateSelection() {
        val s = selection ?: return
        val page = notebook?.pages?.getOrNull(s.pageIndex) ?: return
        val copies = s.strokes.map { it.transformed(Affine.translate(16f, 16f)) }
        history?.replace(page, emptyList(), copies)
        selection = Selection(s.pageIndex, copies)
        listener?.onSelectionChanged(copies.size)
        invalidateNode(s.pageIndex); invalidate()
    }

    // ---------------------------------------------------------------- navigation
    private fun handleNavigation(ev: MotionEvent, action: Int): Boolean {
        if (velocity == null) velocity = VelocityTracker.obtain()
        velocity!!.addMovement(ev)
        scaleDetector.onTouchEvent(ev)
        // focal point of all active pointers
        var sx = 0f; var sy = 0f; var n = 0
        val skip = if (action == MotionEvent.ACTION_POINTER_UP) ev.actionIndex else -1
        for (i in 0 until ev.pointerCount) { if (i == skip) continue; sx += ev.getX(i); sy += ev.getY(i); n++ }
        if (n == 0) n = 1
        val fx = sx / n; val fy = sy / n
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                scroller.forceFinished(true)
                gesture = Gesture.NAVIGATE
                lastFocusX = fx; lastFocusY = fy; navPointerCount = n
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
                gesture = Gesture.NAVIGATE
                lastFocusX = fx; lastFocusY = fy; navPointerCount = n
            }
            MotionEvent.ACTION_MOVE -> {
                if (gesture != Gesture.NAVIGATE) { gesture = Gesture.NAVIGATE; lastFocusX = fx; lastFocusY = fy }
                tx += fx - lastFocusX; ty += fy - lastFocusY
                lastFocusX = fx; lastFocusY = fy
                clampViewport(); notifyPage(); invalidate()
            }
            MotionEvent.ACTION_UP -> endNavigation(true)
            MotionEvent.ACTION_CANCEL -> endNavigation(false)
        }
        return true
    }

    private fun endNavigation(fling: Boolean) {
        val v = velocity
        if (fling && v != null) {
            v.computeCurrentVelocity(1000)
            val vx = v.xVelocity.toInt(); val vy = v.yVelocity.toInt()
            if (hypot(vx.toFloat(), vy.toFloat()) > 200) {
                val contentW = docWidth * zoom; val contentH = docHeight * zoom
                scroller.fling(tx.toInt(), ty.toInt(), vx, vy,
                    min(0, (width - contentW).toInt()), 0, min(0, (height - contentH).toInt()), 0)
                postInvalidateOnAnimation()
            }
        }
        v?.recycle(); velocity = null
        gesture = Gesture.NONE
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            tx = scroller.currX.toFloat(); ty = scroller.currY.toFloat()
            clampViewport(); notifyPage()
            postInvalidateOnAnimation()
        }
    }

    /** Mouse wheel / trackpad scrolling (Samsung DeX, keyboard covers). */
    override fun onGenericMotionEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_SCROLL) {
            val v = ev.getAxisValue(MotionEvent.AXIS_VSCROLL)
            if (ev.metaState and android.view.KeyEvent.META_CTRL_ON != 0) {
                val f = if (v > 0) 1.1f else 0.9f
                val newZoom = (zoom * f).coerceIn(fitZoom * 0.5f, fitZoom * 12f)
                val k = newZoom / zoom
                tx = ev.x - (ev.x - tx) * k; ty = ev.y - (ev.y - ty) * k; zoom = newZoom
            } else ty += v * 64 * dp
            clampViewport(); notifyPage(); invalidate()
            return true
        }
        return super.onGenericMotionEvent(ev)
    }

    // ---------------------------------------------------------------- hover (S Pen air cursor)
    override fun onHoverEvent(ev: MotionEvent): Boolean {
        if (!StylusSupport.isStylus(ev)) return super.onHoverEvent(ev)
        lastStylusTime = now()
        when (ev.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                stylusHovering = true; hoverX = ev.x; hoverY = ev.y
                if (!seenStylus) { seenStylus = true; listener?.onStylusDetected() }
            }
            MotionEvent.ACTION_HOVER_EXIT -> { stylusHovering = false; hoverX = -1f }
        }
        invalidate()
        return true
    }

    override fun onResolvePointerIcon(event: MotionEvent, pointerIndex: Int): PointerIcon? {
        // We draw our own brush-sized cursor for the S Pen.
        if (StylusSupport.isStylus(event, pointerIndex)) return PointerIcon.getSystemIcon(context, PointerIcon.TYPE_NULL)
        return super.onResolvePointerIcon(event, pointerIndex)
    }

    // ---------------------------------------------------------------- drawing
    private val nodes = WeakHashMap<Page, NodeEntry>()
    private class NodeEntry(val node: RenderNode, var revision: Long, var skipKey: Int)

    private fun invalidateNode(i: Int) {
        val p = notebook?.pages?.getOrNull(i) ?: return
        nodes[p]?.revision = -1
    }

    private val deskColor = Color.rgb(0xE9, 0xEB, 0xEF)
    private val shadowPaint = Paint().apply { color = Color.argb(40, 0, 0, 0) }
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val wetPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wetPath = Path()
    private val overlayStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val overlayFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        val nb = notebook
        canvas.drawColor(deskColor)
        if (nb == null) return
        if (needsFit) fitWidthNow() else relayout()
        pendingState?.let { pendingState = null; restoreViewState(it) }
        val visTop = -ty / zoom; val visBottom = (height - ty) / zoom
        val visLeft = -tx / zoom; val visRight = (width - tx) / zoom
        for (i in nb.pages.indices) {
            val page = nb.pages[i]
            val top = pageTops[i]; val left = pageLefts[i]
            if (top > visBottom || top + page.height < visTop) continue
            canvas.save()
            canvas.translate(pageScreenX(i), pageScreenY(i))
            canvas.scale(zoom, zoom)
            // shadow + paper
            canvas.drawRect(1.2f, 1.6f, page.width + 1.2f, page.height + 1.6f, shadowPaint)
            drawBackground(canvas, i, page, max(visLeft - left, 0f), max(visTop - top, 0f),
                min(visRight - left, page.width), min(visBottom - top, page.height))
            // committed ink
            drawInk(canvas, i, page)
            // selection preview & chrome
            selection?.takeIf { it.pageIndex == i }?.let { drawSelection(canvas, it) }
            if (gesture == Gesture.LASSO && penPage == i) drawLasso(canvas)
            if (gesture == Gesture.INK && penPage == i && !useFrontBuffer) drawWetFallback(canvas)
            canvas.restore()
        }
        drawCursor(canvas)
        notifyPage()
    }

    private fun drawBackground(canvas: Canvas, i: Int, page: Page, l: Float, t: Float, r: Float, b: Float) {
        val bg = page.background
        val src = pdf
        if (bg is PageBackground.Pdf && src != null && bg.pageIndex < src.pageCount) {
            val displayW = page.width * zoom
            val bmp = src.pageBitmap(bg.pageIndex, displayW)
            rect.set(0f, 0f, page.width, page.height)
            if (bmp != null) canvas.drawBitmap(bmp, null, rect, bitmapPaint) else canvas.drawRect(rect, Paint().apply { color = Color.WHITE })
            if (src.needsTile(displayW) && r > l && b > t) {
                // PdfRenderer page size may differ slightly from model size; scale accordingly
                val (pw, _) = src.pageSize(bg.pageIndex)
                val k = pw / page.width
                src.tile(bg.pageIndex, zoom / k, l * k, t * k, r * k, b * k)?.let { tile ->
                    rect.set(tile.left / k, tile.top / k, tile.right / k, tile.bottom / k)
                    canvas.drawBitmap(tile.bitmap, null, rect, bitmapPaint)
                }
            }
        } else {
            InkPainter.drawPaper(canvas, page)
        }
    }

    private fun drawInk(canvas: Canvas, i: Int, page: Page) {
        val sel = selection?.takeIf { it.pageIndex == i && !preview.isIdentity }
        val skip = sel?.ids
        if (!canvas.isHardwareAccelerated) {
            InkPainter.drawStrokes(canvas, page.strokes, skip = skip)
            return
        }
        val skipKey = skip?.hashCode() ?: 0
        val entry = nodes.getOrPut(page) { NodeEntry(RenderNode("page-${page.id}"), -1, 0) }
        if (entry.revision != page.revision || entry.skipKey != skipKey || !entry.node.hasDisplayList()) {
            entry.node.setPosition(0, 0, kotlin.math.ceil(page.width).toInt(), kotlin.math.ceil(page.height).toInt())
            val rc = entry.node.beginRecording()
            InkPainter.drawStrokes(rc, page.strokes, skip = skip)
            entry.node.endRecording()
            entry.revision = page.revision; entry.skipKey = skipKey
        }
        canvas.drawRenderNode(entry.node)
    }

    private fun drawSelection(canvas: Canvas, s: Selection) {
        val m = preview
        if (!m.isIdentity) {
            canvas.save()
            canvas.concat(android.graphics.Matrix().apply { setValues(floatArrayOf(m.a, m.c, m.e, m.b, m.d, m.f, 0f, 0f, 1f)) })
            for (st in s.strokes) InkPainter.drawStroke(canvas, st)
            canvas.restore()
        }
        val b = s.bounds
        val x0 = m.mapX(b.left, b.top); val y0 = m.mapY(b.left, b.top)
        val x1 = m.mapX(b.right, b.bottom); val y1 = m.mapY(b.right, b.bottom)
        overlayStroke.color = ACCENT
        overlayStroke.strokeWidth = 1.5f * dp / zoom
        overlayStroke.pathEffect = DashPathEffect(floatArrayOf(6f * dp / zoom, 4f * dp / zoom), 0f)
        canvas.drawRect(x0, y0, x1, y1, overlayStroke)
        overlayStroke.pathEffect = null
        overlayFill.color = ACCENT
        canvas.drawCircle(x1, y1, 7f * dp / zoom, overlayFill)
        overlayFill.color = Color.WHITE
        canvas.drawCircle(x1, y1, 4f * dp / zoom, overlayFill)
    }

    private fun drawLasso(canvas: Canvas) {
        if (lassoPts.size < 4) return
        wetPath.rewind()
        wetPath.moveTo(lassoPts[0], lassoPts[1])
        var k = 2
        while (k < lassoPts.size) { wetPath.lineTo(lassoPts[k], lassoPts[k + 1]); k += 2 }
        overlayStroke.color = ACCENT
        overlayStroke.strokeWidth = 1.5f * dp / zoom
        overlayStroke.pathEffect = DashPathEffect(floatArrayOf(5f * dp / zoom, 4f * dp / zoom), 0f)
        canvas.drawPath(wetPath, overlayStroke)
        overlayStroke.pathEffect = null
    }

    private fun drawWetFallback(canvas: Canvas) {
        val s = penShaper ?: return
        val brush = penBrush ?: return
        if (s.samples.size == 0) return
        wetPath.rewind()
        InkPainter.outlineToPath(StrokeOutliner.outline(s.samples, 0, s.samples.size), wetPath)
        predictedTail?.let { InkPainter.polygonsToPath(it, wetPath) }
        wetPaint.color = brush.color
        canvas.drawPath(wetPath, wetPaint)
    }

    private fun drawCursor(canvas: Canvas) {
        val (x, y) = when {
            gesture == Gesture.ERASE && eraserScreenX >= 0 -> eraserScreenX to eraserScreenY
            stylusHovering && hoverX >= 0 && gesture == Gesture.NONE -> hoverX to hoverY
            else -> return
        }
        overlayStroke.pathEffect = null
        when (val t = if (gesture == Gesture.ERASE) (tool as? InkTool.Eraser ?: InkTool.Eraser()) else tool) {
            is InkTool.Pen -> {
                val r = max(t.brush.size * 0.5f * zoom, 1.5f * dp)
                overlayFill.color = (t.brush.color and 0x00FFFFFF) or (0x99 shl 24)
                canvas.drawCircle(x, y, r, overlayFill)
                overlayStroke.color = Color.argb(140, 255, 255, 255); overlayStroke.strokeWidth = 1f * dp
                canvas.drawCircle(x, y, r + 1f * dp, overlayStroke)
            }
            is InkTool.Eraser -> {
                overlayStroke.color = Color.argb(200, 90, 90, 90); overlayStroke.strokeWidth = 1.2f * dp
                canvas.drawCircle(x, y, t.radiusDp * dp, overlayStroke)
            }
            InkTool.Lasso -> {
                overlayFill.color = ACCENT
                canvas.drawCircle(x, y, 3f * dp, overlayFill)
            }
        }
    }

    companion object {
        const val ACCENT = 0xFF2F6FED.toInt()
    }
}
