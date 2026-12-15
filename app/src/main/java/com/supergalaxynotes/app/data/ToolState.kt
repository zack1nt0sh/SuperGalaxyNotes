package com.supergalaxynotes.app.data

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.supergalaxynotes.ink.android.InkTool
import com.supergalaxynotes.ink.core.Brush
import com.supergalaxynotes.ink.core.BrushType

enum class ToolKind { PEN, HIGHLIGHTER, ERASER, LASSO }

/** Tool settings shared by all tabs (like a real pen case), persisted across launches. */
class ToolState(private val prefs: SharedPreferences) {
    var kind by mutableStateOf(ToolKind.valueOf(prefs.getString("kind", ToolKind.PEN.name)!!))
    var penType by mutableStateOf(BrushType.fromId(prefs.getInt("penType", BrushType.FOUNTAIN.id)))
    var penColor by mutableIntStateOf(prefs.getInt("penColor", PEN_COLORS[0]))
    var penSize by mutableFloatStateOf(prefs.getFloat("penSize", 2.2f))
    var highlighterColor by mutableIntStateOf(prefs.getInt("hlColor", HIGHLIGHTER_COLORS[0]))
    var highlighterSize by mutableFloatStateOf(prefs.getFloat("hlSize", 14f))
    var eraserPartial by mutableStateOf(prefs.getBoolean("eraserPartial", true))
    var eraserSize by mutableFloatStateOf(prefs.getFloat("eraserSize", 12f))
    var fingerDraws by mutableStateOf(prefs.getBoolean("fingerDraws", true))
    var sideButtonErases by mutableStateOf(prefs.getBoolean("sideButtonErases", true))

    fun save() {
        prefs.edit()
            .putString("kind", kind.name).putInt("penType", penType.id).putInt("penColor", penColor).putFloat("penSize", penSize)
            .putInt("hlColor", highlighterColor).putFloat("hlSize", highlighterSize)
            .putBoolean("eraserPartial", eraserPartial).putFloat("eraserSize", eraserSize)
            .putBoolean("fingerDraws", fingerDraws).putBoolean("sideButtonErases", sideButtonErases)
            .apply()
    }

    val inkTool: InkTool
        get() = when (kind) {
            ToolKind.PEN -> InkTool.Pen(Brush(penType, penColor, penSize))
            ToolKind.HIGHLIGHTER -> InkTool.Pen(Brush(BrushType.HIGHLIGHTER, highlighterColor, highlighterSize))
            ToolKind.ERASER -> InkTool.Eraser(eraserPartial, eraserSize)
            ToolKind.LASSO -> InkTool.Lasso
        }

    companion object {
        val PEN_COLORS = intArrayOf(
            0xFF1A1A1A.toInt(), 0xFF1F3A93.toInt(), 0xFF2F6FED.toInt(), 0xFFD32F2F.toInt(), 0xFF2E7D32.toInt(),
            0xFFEF6C00.toInt(), 0xFF7B1FA2.toInt(), 0xFF00838F.toInt(), 0xFF6D4C41.toInt(), 0xFF9E9E9E.toInt(),
        )
        val HIGHLIGHTER_COLORS = intArrayOf(
            0x66FFEB3B, 0x6681D4FA, 0x66A5D6A7, 0x66F48FB1, 0x66FFCC80, 0x66CE93D8,
        )
        val PEN_SIZES = floatArrayOf(0.8f, 1.4f, 2.2f, 3.4f, 5f)
        val HIGHLIGHTER_SIZES = floatArrayOf(8f, 14f, 22f)
        val ERASER_SIZES = floatArrayOf(6f, 12f, 24f)
    }
}
