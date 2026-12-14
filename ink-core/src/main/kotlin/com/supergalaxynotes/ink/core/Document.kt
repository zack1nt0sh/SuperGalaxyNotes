package com.supergalaxynotes.ink.core

import java.util.UUID

/** Paper presets in PDF points (1/72"). */
enum class PaperSize(val width: Float, val height: Float, val label: String) {
    A4(595.28f, 841.89f, "A4"),
    A5(419.53f, 595.28f, "A5"),
    LETTER(612f, 792f, "Letter"),
    WIDE(1024f, 768f, "Wide 4:3"),
    ;
}

enum class TemplateKind(val id: Int) {
    BLANK(0), RULED(1), GRID(2), DOTTED(3), CORNELL(4);

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: BLANK
    }
}

sealed interface PageBackground {
    /** Generated paper. Lines are drawn as vectors both on screen and in exported PDFs. */
    data class Template(
        val kind: TemplateKind,
        val paperColor: Int = 0xFFFFFFFF.toInt(),
        val lineColor: Int = 0xFFC9D3E0.toInt(),
        val spacing: Float = 22f,
    ) : PageBackground

    /** Page [pageIndex] of the notebook's imported source PDF (kept untouched, exported as-is). */
    data class Pdf(val pageIndex: Int) : PageBackground
}

/** A single page. Stroke list is mutated only through [EditHistory] so that undo always works. */
class Page(
    val id: String = UUID.randomUUID().toString(),
    val width: Float,
    val height: Float,
    var background: PageBackground,
    strokes: List<Stroke> = emptyList(),
) {
    private val _strokes = ArrayList(strokes)
    val strokes: List<Stroke> get() = _strokes

    /** Incremented on every change; renderers use it to invalidate caches. */
    @Volatile var revision: Long = 0; private set

    internal fun apply(removed: List<Stroke>, added: List<Stroke>) {
        if (removed.isNotEmpty()) {
            val ids = removed.mapTo(HashSet()) { it.id }
            _strokes.removeAll { it.id in ids }
        }
        _strokes.addAll(added)
        revision++
    }

    internal fun restore(removedWithIndex: List<Pair<Int, Stroke>>, added: List<Stroke>) {
        if (added.isNotEmpty()) {
            val ids = added.mapTo(HashSet()) { it.id }
            _strokes.removeAll { it.id in ids }
        }
        for ((idx, s) in removedWithIndex.sortedBy { it.first }) _strokes.add(idx.coerceIn(0, _strokes.size), s)
        revision++
    }

    fun indexOf(id: Long) = _strokes.indexOfFirst { it.id == id }

    fun strokesIn(box: Box): List<Stroke> = _strokes.filter { it.bounds.intersects(box) }

    fun touch() { revision++ }
}

class Notebook(
    val id: String = UUID.randomUUID().toString(),
    var title: String,
    val createdAt: Long = System.currentTimeMillis(),
    var modifiedAt: Long = createdAt,
    /** Relative file name of the imported PDF inside the notebook folder, or null. */
    var sourcePdf: String? = null,
    pages: List<Page> = emptyList(),
) {
    val pages: MutableList<Page> = ArrayList(pages)

    fun page(id: String) = pages.firstOrNull { it.id == id }

    companion object {
        fun blank(title: String, paper: PaperSize = PaperSize.A4, kind: TemplateKind = TemplateKind.RULED, pageCount: Int = 1) =
            Notebook(title = title).apply {
                repeat(pageCount) { pages += Page(width = paper.width, height = paper.height, background = PageBackground.Template(kind)) }
            }
    }
}
