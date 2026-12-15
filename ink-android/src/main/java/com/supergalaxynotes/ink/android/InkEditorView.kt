package com.supergalaxynotes.ink.android

import android.content.Context
import android.view.ViewGroup
import android.widget.FrameLayout

/**
 * Drop-in editor surface: [InkCanvasView] (document, HWUI vector rendering, input) with a
 * [WetInkLayer] (front-buffered low-latency ink) stacked on top.
 *
 * The same pair can be laid over any other content (e.g. a browser's web contents) by giving the
 * canvas a transparent single-page document — that is how the planned pen browser will reuse it.
 */
class InkEditorView(context: Context, lowLatency: Boolean = true) : FrameLayout(context) {
    val wetLayer: WetInkLayer? = if (lowLatency && StylusSupport.supportsFrontBuffer()) WetInkLayer(context) else null
    val canvas = InkCanvasView(context, wetLayer)

    init {
        addView(canvas, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        wetLayer?.let { addView(it, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)) }
    }
}
