package com.supergalaxynotes.ink.core

/** Undo / redo for a notebook. Every mutation of strokes or page list goes through here. */
class EditHistory(private val notebook: Notebook, private val limit: Int = 300) {

    sealed interface Edit {
        /** Strokes replaced on a page (add = no removed, erase = no added, move = both). */
        class Strokes(val pageId: String, val removed: List<Pair<Int, Stroke>>, val added: List<Stroke>) : Edit
        class InsertPage(val index: Int, val page: Page) : Edit
        class DeletePage(val index: Int, val page: Page) : Edit
    }

    private val undo = ArrayDeque<Edit>()
    private val redo = ArrayDeque<Edit>()
    private val listeners = ArrayList<() -> Unit>()

    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun changed() { notebook.modifiedAt = System.currentTimeMillis(); listeners.forEach { it() } }

    private fun push(e: Edit) {
        lastMergeKey = null
        undo.addLast(e)
        while (undo.size > limit) undo.removeFirst()
        redo.clear()
    }

    private var lastMergeKey: Any? = null

    /**
     * Replace [removed] by [added] on [page]. No-op when both lists are empty.
     * Consecutive calls with the same non-null [mergeKey] (e.g. one eraser gesture) collapse into
     * a single undo step.
     */
    fun replace(page: Page, removed: List<Stroke>, added: List<Stroke>, mergeKey: Any? = null) {
        if (removed.isEmpty() && added.isEmpty()) return
        val withIdx = removed.map { page.indexOf(it.id) to it }.filter { it.first >= 0 }
        page.apply(removed, added)
        val prev = undo.lastOrNull()
        if (mergeKey != null && mergeKey == lastMergeKey && prev is Edit.Strokes && prev.pageId == page.id && redo.isEmpty()) {
            val prevAddedIds = prev.added.mapTo(HashSet()) { it.id }
            val removedIds = removed.mapTo(HashSet()) { it.id }
            val mergedRemoved = prev.removed + withIdx.filter { it.second.id !in prevAddedIds }
            val mergedAdded = prev.added.filter { it.id !in removedIds } + added
            undo.removeLast()
            undo.addLast(Edit.Strokes(page.id, mergedRemoved, mergedAdded))
        } else {
            push(Edit.Strokes(page.id, withIdx, added))
        }
        lastMergeKey = mergeKey
        changed()
    }

    fun addStroke(page: Page, stroke: Stroke) = replace(page, emptyList(), listOf(stroke))

    fun insertPage(index: Int, page: Page) {
        val i = index.coerceIn(0, notebook.pages.size)
        notebook.pages.add(i, page)
        push(Edit.InsertPage(i, page))
        changed()
    }

    fun deletePage(index: Int) {
        if (notebook.pages.size <= 1 || index !in notebook.pages.indices) return
        val p = notebook.pages.removeAt(index)
        push(Edit.DeletePage(index, p))
        changed()
    }

    fun undo(): Edit? {
        lastMergeKey = null
        val e = undo.removeLastOrNull() ?: return null
        revert(e)
        redo.addLast(e)
        changed()
        return e
    }

    fun redo(): Edit? {
        val e = redo.removeLastOrNull() ?: return null
        reapply(e)
        undo.addLast(e)
        changed()
        return e
    }

    private fun revert(e: Edit) = when (e) {
        is Edit.Strokes -> notebook.page(e.pageId)?.restore(e.removed, e.added) ?: Unit
        is Edit.InsertPage -> { notebook.pages.remove(e.page); Unit }
        is Edit.DeletePage -> notebook.pages.add(e.index.coerceIn(0, notebook.pages.size), e.page)
    }

    private fun reapply(e: Edit) = when (e) {
        is Edit.Strokes -> notebook.page(e.pageId)?.apply(e.removed.map { it.second }, e.added) ?: Unit
        is Edit.InsertPage -> notebook.pages.add(e.index.coerceIn(0, notebook.pages.size), e.page)
        is Edit.DeletePage -> { notebook.pages.remove(e.page); Unit }
    }
}
