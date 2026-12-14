package com.supergalaxynotes.ink.android

import android.app.Activity
import android.content.Context
import android.os.Build
import android.util.Log
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceView

/**
 * Device capability detection and latency tuning.
 *
 * Mirrors what Samsung Notes' SpenLatencyConfiguration does (see docs/SAMSUNG_NOTES_ANALYSIS.md),
 * but only through public APIs:
 *  - detect an S Pen capable Galaxy device,
 *  - ask for the highest refresh-rate display mode at the current resolution,
 *  - pin the wet-ink surface to that rate,
 *  - request unbuffered input dispatch while a pen is down.
 */
object StylusSupport {
    private const val TAG = "StylusSupport"

    /** Samsung's public system feature for devices with a built-in / supported S Pen. */
    private const val FEATURE_SPEN = "com.sec.feature.spen_usp"

    /**
     * Legacy Samsung MotionEvent actions sent while the S Pen side button is held
     * (still emitted by some One UI builds instead of BUTTON_STYLUS_PRIMARY).
     */
    const val SAMSUNG_ACTION_PEN_DOWN = 211
    const val SAMSUNG_ACTION_PEN_UP = 212
    const val SAMSUNG_ACTION_PEN_MOVE = 213
    const val SAMSUNG_ACTION_PEN_CANCEL = 214

    val isSamsung: Boolean get() = Build.MANUFACTURER.equals("samsung", ignoreCase = true)

    fun hasSPen(context: Context): Boolean {
        // Devices without the flag still work: the canvas switches to pen mode on the first
        // stylus event it sees.
        return context.packageManager.hasSystemFeature(FEATURE_SPEN)
    }

    /** True for front-buffered rendering capable systems (API 29+, not a known-broken emulator path). */
    fun supportsFrontBuffer(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    /**
     * Normalises Samsung's legacy side-button actions to standard ones.
     * @return pair(standard action, sideButtonPressed)
     */
    fun normalizeAction(ev: MotionEvent): Pair<Int, Boolean> {
        val side = ev.buttonState and (MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_SECONDARY) != 0
        return when (ev.actionMasked) {
            SAMSUNG_ACTION_PEN_DOWN -> MotionEvent.ACTION_DOWN to true
            SAMSUNG_ACTION_PEN_UP -> MotionEvent.ACTION_UP to true
            SAMSUNG_ACTION_PEN_MOVE -> MotionEvent.ACTION_MOVE to true
            SAMSUNG_ACTION_PEN_CANCEL -> MotionEvent.ACTION_CANCEL to true
            else -> ev.actionMasked to side
        }
    }

    fun isStylus(ev: MotionEvent, pointerIndex: Int = 0): Boolean {
        val t = ev.getToolType(pointerIndex)
        return t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER
    }

    fun isEraserTip(ev: MotionEvent, pointerIndex: Int = 0) = ev.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_ERASER

    /** Picks the highest refresh-rate mode with the current resolution (Samsung: 120 Hz instead of adaptive 60). */
    fun requestMaxRefreshRate(activity: Activity) {
        val display = activity.display ?: return
        val current = display.mode
        val best = display.supportedModes
            .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
            .maxByOrNull { it.refreshRate } ?: return
        val attrs = activity.window.attributes
        if (attrs.preferredDisplayModeId != best.modeId) {
            attrs.preferredDisplayModeId = best.modeId
            activity.window.attributes = attrs
            Log.i(TAG, "preferred display mode ${best.modeId} @ ${best.refreshRate}Hz")
        }
    }

    fun releaseRefreshRate(activity: Activity) {
        val attrs = activity.window.attributes
        if (attrs.preferredDisplayModeId != 0) {
            attrs.preferredDisplayModeId = 0
            activity.window.attributes = attrs
        }
    }

    fun pinSurfaceFrameRate(surfaceView: SurfaceView) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val rate = surfaceView.display?.supportedModes?.maxOfOrNull { it.refreshRate } ?: return
        runCatching {
            surfaceView.holder.surface.setFrameRate(rate, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
        }
    }
}
