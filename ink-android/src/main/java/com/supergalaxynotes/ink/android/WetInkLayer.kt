package com.supergalaxynotes.ink.android

import android.content.Context
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.util.Log
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.graphics.lowlatency.CanvasFrontBufferedRenderer

/**
 * Transparent [SurfaceView] that shows "wet" ink with front-buffered rendering.
 *
 * This is the same architecture Samsung Notes uses (SPenRendererAdapterAGLL wraps
 * androidx.graphics.lowlatency.GLFrontBufferedRenderer): segments of the stroke that is being
 * written are drawn straight into the buffer that is being scanned out, so they appear without
 * waiting for vsync / triple buffering. Once the stroke is committed to the document, the
 * normal (HWUI) canvas draws it and this layer is cleared.
 *
 * Segments arrive already transformed to view pixels, so the worker thread needs no shared state.
 */
class WetInkLayer(context: Context) : SurfaceView(context) {

    /** A piece of wet ink in view pixel coordinates. */
    class Segment(val polygons: List<FloatArray>, val color: Int)

    private var renderer: CanvasFrontBufferedRenderer<Segment>? = null
    @Volatile var isReady = false; private set

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val path = Path()

    private val callback = object : CanvasFrontBufferedRenderer.Callback<Segment> {
        override fun onDrawFrontBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, param: Segment) {
            path.rewind()
            InkPainter.polygonsToPath(param.polygons, path)
            paint.color = param.color
            canvas.drawPath(path, paint)
        }

        override fun onDrawMultiBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, params: Collection<Segment>) {
            // Committed ink is drawn by the regular view hierarchy; this layer only ever holds wet ink.
            canvas.drawColor(Color.TRANSPARENT, BlendMode.CLEAR)
        }
    }

    init {
        setZOrderOnTop(true)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        isClickable = false
        isFocusable = false
        holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) { StylusSupport.pinSurfaceFrameRate(this@WetInkLayer) }
            override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) { isReady = renderer != null }
            override fun surfaceDestroyed(h: SurfaceHolder) { isReady = false }
        })
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (renderer == null && StylusSupport.supportsFrontBuffer()) {
            renderer = try {
                CanvasFrontBufferedRenderer(this, callback)
            } catch (t: Throwable) {
                Log.w("WetInkLayer", "Front-buffered rendering unavailable, falling back to HWUI", t)
                null
            }
        }
    }

    override fun onDetachedFromWindow() {
        renderer?.release(true)
        renderer = null
        isReady = false
        super.onDetachedFromWindow()
    }

    /** Draw a new wet segment immediately (front buffer). */
    fun draw(segment: Segment): Boolean {
        val r = renderer ?: return false
        if (!isReady || !r.isValid()) return false
        r.renderFrontBufferedLayer(segment)
        return true
    }

    /** Remove all wet ink (after the committed stroke is visible in the main view). */
    fun clear() {
        val r = renderer ?: return
        if (r.isValid()) r.clear()
    }

    /** Drop wet ink without committing (cancelled stroke / palm). */
    fun cancel() {
        val r = renderer ?: return
        if (r.isValid()) { r.cancel(); r.clear() }
    }
}
