package com.supergalaxynotes.ink.core

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import kotlin.math.PI
import kotlin.math.roundToInt

/**
 * Binary, versioned, loss-less storage of notebooks.
 *
 * Layout of a notebook folder:
 * ```
 * <root>/<notebookId>/notebook.sgn      metadata + page list (no strokes)
 * <root>/<notebookId>/pages/<pageId>.ink   strokes of one page (deflate-compressed)
 * <root>/<notebookId>/source.pdf        imported PDF, if any (never modified)
 * ```
 * Pages are stored separately so that autosave only rewrites the pages that changed.
 */
object NotebookCodec {
    private const val META_MAGIC = 0x53474E42 // "SGNB"
    private const val INK_MAGIC = 0x53474E49 // "SGNI"
    private const val VERSION = 1

    fun writeMeta(nb: Notebook, out: OutputStream) {
        val d = DataOutputStream(BufferedOutputStream(out))
        d.writeInt(META_MAGIC); d.writeInt(VERSION)
        d.writeUTF(nb.id); d.writeUTF(nb.title)
        d.writeLong(nb.createdAt); d.writeLong(nb.modifiedAt)
        d.writeBoolean(nb.sourcePdf != null); nb.sourcePdf?.let { d.writeUTF(it) }
        d.writeInt(nb.pages.size)
        for (p in nb.pages) {
            d.writeUTF(p.id); d.writeFloat(p.width); d.writeFloat(p.height)
            when (val bg = p.background) {
                is PageBackground.Template -> {
                    d.writeByte(0); d.writeByte(bg.kind.id); d.writeInt(bg.paperColor); d.writeInt(bg.lineColor); d.writeFloat(bg.spacing)
                }
                is PageBackground.Pdf -> { d.writeByte(1); d.writeInt(bg.pageIndex) }
            }
        }
        d.flush()
    }

    /** Reads metadata; pages are returned without strokes. */
    fun readMeta(input: InputStream): Notebook {
        val d = DataInputStream(BufferedInputStream(input))
        if (d.readInt() != META_MAGIC) throw IOException("Not a SuperGalaxyNotes notebook")
        val v = d.readInt()
        if (v > VERSION) throw IOException("Notebook format v$v is newer than this app")
        val id = d.readUTF(); val title = d.readUTF()
        val created = d.readLong(); val modified = d.readLong()
        val src = if (d.readBoolean()) d.readUTF() else null
        val n = d.readInt()
        val pages = ArrayList<Page>(n)
        repeat(n) {
            val pid = d.readUTF(); val w = d.readFloat(); val h = d.readFloat()
            val bg = when (d.readByte().toInt()) {
                0 -> PageBackground.Template(TemplateKind.fromId(d.readByte().toInt()), d.readInt(), d.readInt(), d.readFloat())
                else -> PageBackground.Pdf(d.readInt())
            }
            pages += Page(pid, w, h, bg)
        }
        return Notebook(id, title, created, modified, src, pages)
    }

    fun writeStrokes(strokes: List<Stroke>, out: OutputStream) {
        val def = DeflaterOutputStream(out)
        val d = DataOutputStream(BufferedOutputStream(def))
        d.writeInt(INK_MAGIC); d.writeInt(VERSION)
        d.writeInt(strokes.size)
        for (s in strokes) {
            d.writeLong(s.id)
            d.writeByte(s.brush.type.id); d.writeInt(s.brush.color); d.writeFloat(s.brush.size)
            val p = s.points
            d.writeInt(p.size)
            for (i in 0 until p.size) {
                d.writeFloat(p.xs[i]); d.writeFloat(p.ys[i])
                d.writeShort((p.pressures[i].coerceIn(0f, 1f) * 65535f).roundToInt())
                d.writeShort((p.tilts[i].coerceIn(0f, HALF_PI) / HALF_PI * 65535f).roundToInt())
                d.writeShort(((p.orientations[i] + PI_F) / (2 * PI_F) * 65535f).roundToInt().coerceIn(0, 65535))
                d.writeFloat(p.times[i])
            }
        }
        d.flush()
        def.finish()
    }

    fun readStrokes(input: InputStream): List<Stroke> {
        val d = DataInputStream(BufferedInputStream(InflaterInputStream(input)))
        if (d.readInt() != INK_MAGIC) throw IOException("Bad ink page")
        val v = d.readInt()
        if (v > VERSION) throw IOException("Ink format v$v is newer than this app")
        val n = d.readInt()
        val out = ArrayList<Stroke>(n)
        repeat(n) {
            val id = d.readLong()
            val brush = Brush(BrushType.fromId(d.readByte().toInt()), d.readInt(), d.readFloat())
            val m = d.readInt()
            val xs = FloatArray(m); val ys = FloatArray(m); val ps = FloatArray(m)
            val ts = FloatArray(m); val os = FloatArray(m); val tm = FloatArray(m)
            for (i in 0 until m) {
                xs[i] = d.readFloat(); ys[i] = d.readFloat()
                ps[i] = d.readUnsignedShort() / 65535f
                ts[i] = d.readUnsignedShort() / 65535f * HALF_PI
                os[i] = d.readUnsignedShort() / 65535f * 2 * PI_F - PI_F
                tm[i] = d.readFloat()
            }
            out += Stroke(id, brush, StrokePoints(xs, ys, ps, ts, os, tm))
        }
        return out
    }

    private const val PI_F = PI.toFloat()
    private const val HALF_PI = (PI / 2).toFloat()
}

/** File-system repository for notebooks (pure JVM, used by the Android app). */
class NotebookStore(val root: File) {
    init { root.mkdirs() }

    fun dirOf(id: String) = File(root, id)
    private fun metaFile(id: String) = File(dirOf(id), "notebook.sgn")
    private fun pageFile(nbId: String, pageId: String) = File(File(dirOf(nbId), "pages"), "$pageId.ink")
    fun sourcePdfFile(nb: Notebook): File? = nb.sourcePdf?.let { File(dirOf(nb.id), it) }

    /** Page revisions persisted last time (to only write dirty pages). */
    private val savedRevisions = HashMap<String, Long>()

    fun listIds(): List<String> = root.listFiles()?.filter { File(it, "notebook.sgn").isFile }?.map { it.name } ?: emptyList()

    fun loadMeta(id: String): Notebook = metaFile(id).inputStream().use { NotebookCodec.readMeta(it) }

    fun listMeta(): List<Notebook> = listIds().mapNotNull { runCatching { loadMeta(it) }.getOrNull() }
        .sortedByDescending { it.modifiedAt }

    /** Loads a notebook including all strokes. */
    fun load(id: String): Notebook {
        val meta = loadMeta(id)
        val pages = meta.pages.map { p ->
            val f = pageFile(id, p.id)
            val strokes = if (f.isFile) f.inputStream().use { NotebookCodec.readStrokes(it) } else emptyList()
            Page(p.id, p.width, p.height, p.background, strokes).also { savedRevisions[key(id, it.id)] = it.revision }
        }
        return Notebook(meta.id, meta.title, meta.createdAt, meta.modifiedAt, meta.sourcePdf, pages)
    }

    private fun key(nb: String, page: String) = "$nb/$page"

    /**
     * Captures everything that needs writing. Call on the thread that owns the notebook (UI thread);
     * then call [PendingSave.write] on a background thread.
     */
    fun prepareSave(nb: Notebook, force: Boolean = false): PendingSave {
        val dirty = ArrayList<Triple<String, Long, List<Stroke>>>()
        for (p in nb.pages) {
            val k = key(nb.id, p.id)
            if (!force && savedRevisions[k] == p.revision && pageFile(nb.id, p.id).isFile) continue
            dirty += Triple(p.id, p.revision, ArrayList(p.strokes))
        }
        val meta = java.io.ByteArrayOutputStream().also { NotebookCodec.writeMeta(nb, it) }.toByteArray()
        return PendingSave(nb.id, dirty, meta, nb.pages.mapTo(HashSet()) { it.id })
    }

    inner class PendingSave internal constructor(
        private val nbId: String,
        private val dirty: List<Triple<String, Long, List<Stroke>>>,
        private val meta: ByteArray,
        private val livePages: Set<String>,
    ) {
        val isMetaOnly get() = dirty.isEmpty()
        fun write() = synchronized(this@NotebookStore) {
            val dir = dirOf(nbId)
            File(dir, "pages").mkdirs()
            for ((pid, rev, strokes) in dirty) {
                atomicWrite(pageFile(nbId, pid)) { NotebookCodec.writeStrokes(strokes, it) }
                savedRevisions[key(nbId, pid)] = rev
            }
            atomicWrite(metaFile(nbId)) { it.write(meta) }
            File(dir, "pages").listFiles()?.forEach { f ->
                if (f.name.endsWith(".ink") && f.name.removeSuffix(".ink") !in livePages) f.delete()
            }
        }
    }

    /** Synchronous save (tests / background contexts that own the notebook). */
    fun save(nb: Notebook, force: Boolean = false) = prepareSave(nb, force).write()

    fun delete(id: String) { dirOf(id).deleteRecursively() }

    fun rename(id: String, title: String) {
        val nb = loadMeta(id)
        nb.title = title
        atomicWrite(metaFile(id)) { NotebookCodec.writeMeta(nb, it) }
    }

    private fun atomicWrite(target: File, block: (OutputStream) -> Unit) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.outputStream().use { block(it); it.fd.sync() }
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) throw IOException("Cannot write $target")
        }
    }
}
