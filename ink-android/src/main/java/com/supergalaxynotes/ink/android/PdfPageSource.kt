package com.supergalaxynotes.ink.android

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
import android.util.LruCache
import java.io.Closeable
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Renders pages of an imported PDF for display. The original PDF is never modified; the exporter
 * re-uses the original page objects, so exported PDFs keep their text/vector content.
 *
 * Two levels: a whole-page bitmap at a bucketed resolution, plus (when zoomed in further than the
 * bucket allows) a tile covering just the visible region at exact screen resolution.
 */
class PdfPageSource(file: File) : Closeable {
    private val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = PdfRenderer(fd)
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "pdf-render").apply { priority = Thread.NORM_PRIORITY - 1 } }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false

    val pageCount: Int = renderer.pageCount
    private val sizes: List<Pair<Float, Float>> = (0 until pageCount).map { i ->
        renderer.openPage(i).use { it.width.toFloat() to it.height.toFloat() }
    }

    fun pageSize(i: Int) = sizes[i]

    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 6).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val pending = HashSet<String>()

    class Tile(val bitmap: Bitmap, val left: Float, val top: Float, val right: Float, val bottom: Float)
    private val tiles = HashMap<Int, Tile>()
    private var tilePending: String? = null

    /** Listener invoked on the main thread whenever a new bitmap becomes available. */
    var onUpdated: (() -> Unit)? = null

    /**
     * Best bitmap available now for page [index] when displayed [displayWidthPx] wide.
     * Schedules a better one if needed.
     */
    fun pageBitmap(index: Int, displayWidthPx: Float): Bitmap? {
        val bucket = BUCKETS.firstOrNull { it >= displayWidthPx } ?: BUCKETS.last()
        val key = "$index@$bucket"
        cache.get(key)?.let { return it }
        schedule(key) { renderWhole(index, bucket) }
        // fall back to any other resolution of the same page
        for (b in BUCKETS.reversed()) cache.get("$index@$b")?.let { return it }
        return null
    }

    /** True when the page is displayed larger than the biggest whole-page bucket. */
    fun needsTile(displayWidthPx: Float) = displayWidthPx > BUCKETS.last() * 1.05f

    /**
     * High-resolution tile for the visible region [l,t,r,b] (page points) at [pxPerPt].
     * Returns the last tile (possibly stale) immediately.
     */
    fun tile(index: Int, pxPerPt: Float, l: Float, t: Float, r: Float, b: Float): Tile? {
        val current = tiles[index]
        val key = "tile:$index:${(pxPerPt * 100).roundToInt()}:${l.roundToInt()}:${t.roundToInt()}:${r.roundToInt()}:${b.roundToInt()}"
        val fresh = current != null && current.left <= l && current.top <= t && current.right >= r && current.bottom >= b &&
            current.bitmap.width.toFloat() / (current.right - current.left) >= pxPerPt * 0.98f
        if (!fresh && tilePending != key) {
            tilePending = key
            executor.execute {
                if (closed) return@execute
                val tile = runCatching { renderTile(index, pxPerPt, l, t, r, b) }.onFailure { Log.w(TAG, "tile", it) }.getOrNull()
                main.post {
                    if (tilePending == key) tilePending = null
                    if (tile != null && !closed) { tiles[index]?.bitmap?.recycle(); tiles[index] = tile; onUpdated?.invoke() }
                }
            }
        }
        return current
    }

    private fun schedule(key: String, work: () -> Bitmap?) {
        if (!pending.add(key)) return
        executor.execute {
            if (closed) return@execute
            val bmp = runCatching { work() }.onFailure { Log.w(TAG, "render $key", it) }.getOrNull()
            main.post {
                pending.remove(key)
                if (bmp != null && !closed) { cache.put(key, bmp); onUpdated?.invoke() }
            }
        }
    }

    private fun renderWhole(index: Int, widthPx: Int): Bitmap {
        val (w, h) = sizes[index]
        val scale = widthPx / w
        val bmp = Bitmap.createBitmap(widthPx, ceil(h * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        synchronized(renderer) {
            renderer.openPage(index).use { p ->
                p.render(bmp, null, Matrix().apply { setScale(scale, scale) }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
        }
        return bmp
    }

    private fun renderTile(index: Int, pxPerPt: Float, l: Float, t: Float, r: Float, b: Float): Tile {
        val wPx = ceil((r - l) * pxPerPt).toInt().coerceIn(1, 4096)
        val hPx = ceil((b - t) * pxPerPt).toInt().coerceIn(1, 4096)
        val bmp = Bitmap.createBitmap(wPx, hPx, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        val m = Matrix().apply { setScale(pxPerPt, pxPerPt); postTranslate(-l * pxPerPt, -t * pxPerPt) }
        synchronized(renderer) {
            renderer.openPage(index).use { p -> p.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
        }
        return Tile(bmp, l, t, l + wPx / pxPerPt, t + hPx / pxPerPt)
    }

    /** Synchronous render for thumbnails / background work (do not call on the main thread). */
    fun renderBlocking(index: Int, widthPx: Int): Bitmap = renderWhole(index, widthPx)

    override fun close() {
        closed = true
        executor.execute {
            runCatching { renderer.close() }
            runCatching { fd.close() }
        }
        executor.shutdown()
        cache.evictAll()
        tiles.values.forEach { it.bitmap.recycle() }
        tiles.clear()
    }

    companion object {
        private const val TAG = "PdfPageSource"
        private val BUCKETS = intArrayOf(256, 512, 1024, 1600, 2400)
    }
}
