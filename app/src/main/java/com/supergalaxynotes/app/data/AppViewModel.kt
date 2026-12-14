package com.supergalaxynotes.app.data

import android.app.Application
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.supergalaxynotes.app.pdf.PdfExporter
import com.supergalaxynotes.app.pdf.PdfImporter
import com.supergalaxynotes.ink.android.InkCanvasView
import com.supergalaxynotes.ink.android.PdfPageSource
import com.supergalaxynotes.ink.core.EditHistory
import com.supergalaxynotes.ink.core.Notebook
import com.supergalaxynotes.ink.core.NotebookStore
import com.supergalaxynotes.ink.core.Page
import com.supergalaxynotes.ink.core.PageBackground
import com.supergalaxynotes.ink.core.PaperSize
import com.supergalaxynotes.ink.core.TemplateKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** A notebook opened in a tab. */
class OpenNotebook(val notebook: Notebook, val history: EditHistory, val pdf: PdfPageSource?) {
    var viewState: InkCanvasView.ViewState? = null
    /** Bumped on every edit so Compose re-reads undo/redo state. */
    var version by mutableIntStateOf(0)
    var title by mutableStateOf(notebook.title)
    internal var saveJob: Job? = null
}

data class LibraryItem(val id: String, val title: String, val modifiedAt: Long, val pageCount: Int, val isPdf: Boolean, val dir: File)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val store = NotebookStore(File(app.filesDir, "notebooks"))
    private val prefs = app.getSharedPreferences("app", Context.MODE_PRIVATE)

    var library by mutableStateOf<List<LibraryItem>>(emptyList()); private set
    val tabs = mutableStateListOf<OpenNotebook>()
    /** -1 = library ("home" tab). */
    var activeTab by mutableIntStateOf(-1)
    var busy by mutableStateOf<String?>(null); private set
    var message by mutableStateOf<String?>(null)

    val tools = ToolState(prefs)

    /** True once the user opened/selected/created something (restore must not steal focus). */
    private var userActed = false

    /** Set once the app switched to "pen writes, finger navigates" after seeing an S Pen. */
    var autoPenModeApplied: Boolean
        get() = prefs.getBoolean("autoPen", false)
        set(v) { prefs.edit().putBoolean("autoPen", v).apply() }

    init {
        refreshLibrary()
        restoreTabs()
    }

    fun refreshLibrary() {
        viewModelScope.launch {
            library = withContext(Dispatchers.IO) {
                store.listMeta().map { LibraryItem(it.id, it.title, it.modifiedAt, it.pages.size, it.sourcePdf != null, store.dirOf(it.id)) }
            }
        }
    }

    // ------------------------------------------------------------------ tabs
    private fun persistTabs() {
        prefs.edit().putString("tabs", tabs.joinToString(",") { it.notebook.id })
            .putString("activeTab", tabs.getOrNull(activeTab)?.notebook?.id ?: "").apply()
    }

    private fun restoreTabs() {
        val ids = prefs.getString("tabs", "")!!.split(',').filter { it.isNotBlank() }
        val active = prefs.getString("activeTab", "")
        if (ids.isEmpty()) return
        viewModelScope.launch {
            val restored = withContext(Dispatchers.IO) { ids.mapNotNull { id -> runCatching { load(id) }.getOrNull() } }
                .filter { r -> tabs.none { it.notebook.id == r.notebook.id } }
            // The user may already have opened/created something while we were loading:
            // put restored tabs in front without stealing focus.
            tabs.addAll(0, restored)
            activeTab = if (userActed) { if (activeTab >= 0) activeTab + restored.size else activeTab }
                        else tabs.indexOfFirst { it.notebook.id == active }
            persistTabs()
        }
    }

    private fun load(id: String): OpenNotebook {
        val nb = store.load(id)
        val pdf = store.sourcePdfFile(nb)?.takeIf { it.isFile }?.let { runCatching { PdfPageSource(it) }.getOrNull() }
        return wrap(nb, pdf)
    }

    private fun wrap(nb: Notebook, pdf: PdfPageSource?): OpenNotebook {
        val h = EditHistory(nb)
        val tab = OpenNotebook(nb, h, pdf)
        h.addListener { tab.version++; scheduleSave(tab) }
        return tab
    }

    fun open(id: String) {
        userActed = true
        val existing = tabs.indexOfFirst { it.notebook.id == id }
        if (existing >= 0) { activeTab = existing; persistTabs(); return }
        viewModelScope.launch {
            busy = "開いています…"
            val tab = withContext(Dispatchers.IO) { runCatching { load(id) } }
            busy = null
            tab.onSuccess { tabs += it; activeTab = tabs.lastIndex; persistTabs() }
                .onFailure { Log.e(TAG, "open", it); message = "ノートを開けませんでした: ${it.message}" }
        }
    }

    fun select(index: Int) { userActed = true; activeTab = index; persistTabs() }

    fun closeTab(index: Int) {
        val tab = tabs.getOrNull(index) ?: return
        saveNow(tab) { tab.pdf?.close() }
        tabs.removeAt(index)
        activeTab = when {
            tabs.isEmpty() -> -1
            activeTab > index -> activeTab - 1
            activeTab == index -> (index - 1).coerceAtLeast(if (tabs.isEmpty()) -1 else 0)
            else -> activeTab
        }
        persistTabs()
        refreshLibrary()
    }

    // ------------------------------------------------------------------ create / import
    fun createNotebook(title: String, paper: PaperSize, template: TemplateKind) {
        userActed = true
        val nb = Notebook.blank(title.ifBlank { "無題のノート" }, paper, template)
        val tab = wrap(nb, null)
        tabs += tab
        activeTab = tabs.lastIndex
        persistTabs()
        saveNow(tab) { refreshLibrary() }
    }

    fun importPdf(uri: Uri) {
        userActed = true
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            busy = "PDF を読み込んでいます…"
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val nb = PdfImporter.import(ctx, store, uri)
                    store.sourcePdfFile(nb)?.let { src -> runCatching { Thumbnails.write(store.dirOf(nb.id), nb.pages[0], emptyList(), src) } }
                    nb.id
                }
            }
            busy = null
            res.onSuccess { refreshLibrary(); open(it) }
                .onFailure { Log.e(TAG, "import", it); message = "PDF を読み込めませんでした: ${it.message}" }
        }
    }

    // ------------------------------------------------------------------ pages
    fun addPage(tab: OpenNotebook, after: Int) {
        val nb = tab.notebook
        val ref = nb.pages.getOrNull(after) ?: nb.pages.last()
        val bg = ref.background as? PageBackground.Template ?: PageBackground.Template(TemplateKind.RULED)
        tab.history.insertPage(after + 1, Page(width = if (ref.background is PageBackground.Template) ref.width else PaperSize.A4.width,
            height = if (ref.background is PageBackground.Template) ref.height else PaperSize.A4.height, background = bg))
    }

    fun deletePage(tab: OpenNotebook, index: Int) = tab.history.deletePage(index)

    fun rename(id: String, title: String) {
        tabs.firstOrNull { it.notebook.id == id }?.let { it.notebook.title = title; it.title = title; scheduleSave(it, 0) }
            ?: viewModelScope.launch { withContext(Dispatchers.IO) { store.rename(id, title) }; refreshLibrary() }
        refreshLibrary()
    }

    fun delete(id: String) {
        val i = tabs.indexOfFirst { it.notebook.id == id }
        if (i >= 0) { tabs[i].saveJob?.cancel(); tabs[i].pdf?.close(); tabs.removeAt(i); activeTab = -1; persistTabs() }
        viewModelScope.launch { withContext(Dispatchers.IO) { store.delete(id) }; refreshLibrary() }
    }

    // ------------------------------------------------------------------ export
    fun exportPdf(id: String, target: Uri) {
        val ctx = getApplication<Application>()
        val open = tabs.firstOrNull { it.notebook.id == id }
        // snapshot on the main thread
        val snapshot = open?.notebook?.pages?.associateWith { ArrayList(it.strokes) }
        viewModelScope.launch {
            busy = "PDF を書き出しています…"
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val nb = open?.notebook ?: store.load(id)
                    ctx.contentResolver.openOutputStream(target, "wt")!!.use { out ->
                        PdfExporter.export(nb, store.sourcePdfFile(nb), out) { p -> snapshot?.get(p) ?: p.strokes }
                    }
                }
            }
            busy = null
            message = res.fold({ "ベクター PDF を書き出しました" }, { Log.e(TAG, "export", it); "書き出しに失敗しました: ${it.message}" })
        }
    }

    // ------------------------------------------------------------------ saving
    private fun scheduleSave(tab: OpenNotebook, delayMs: Long = 1200) {
        tab.saveJob?.cancel()
        tab.saveJob = viewModelScope.launch {
            delay(delayMs)
            saveNowInternal(tab)
        }
    }

    private suspend fun saveNowInternal(tab: OpenNotebook) {
        val pending = store.prepareSave(tab.notebook)
        val cover = tab.notebook.pages.firstOrNull()
        val coverStrokes = cover?.let { ArrayList(it.strokes) }
        withContext(Dispatchers.IO) {
            runCatching {
                pending.write()
                if (cover != null) Thumbnails.write(store.dirOf(tab.notebook.id), cover, coverStrokes!!, store.sourcePdfFile(tab.notebook))
            }.onFailure { Log.e(TAG, "save", it) }
        }
    }

    fun saveNow(tab: OpenNotebook, then: () -> Unit = {}) {
        tab.saveJob?.cancel()
        tab.saveJob = viewModelScope.launch { saveNowInternal(tab); then() }
    }

    fun saveAll() = tabs.forEach { saveNow(it) }

    override fun onCleared() {
        tabs.forEach { it.pdf?.close() }
        super.onCleared()
    }

    companion object { private const val TAG = "AppViewModel" }
}
