package com.supergalaxynotes.app.pdf

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.supergalaxynotes.ink.core.Notebook
import com.supergalaxynotes.ink.core.NotebookStore
import com.supergalaxynotes.ink.core.Page
import com.supergalaxynotes.ink.core.PageBackground
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.IOException

object PdfImporter {
    const val SOURCE_NAME = "source.pdf"

    fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    /** Copies the PDF into a new notebook folder and creates one annotatable page per PDF page. Blocking. */
    fun import(context: Context, store: NotebookStore, uri: Uri, title: String? = null): Notebook {
        val name = title ?: displayName(context, uri)?.removeSuffix(".pdf")?.removeSuffix(".PDF") ?: "Imported PDF"
        val nb = Notebook(title = name)
        val dir = store.dirOf(nb.id).apply { mkdirs() }
        val target = File(dir, SOURCE_NAME)
        try {
            context.contentResolver.openInputStream(uri)?.use { input -> target.outputStream().use { input.copyTo(it) } }
                ?: throw IOException("Cannot read $uri")
            ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { r ->
                    for (i in 0 until r.pageCount) {
                        r.openPage(i).use { p ->
                            nb.pages += Page(width = p.width.toFloat(), height = p.height.toFloat(), background = PageBackground.Pdf(i))
                        }
                    }
                }
            }
            if (nb.pages.isEmpty()) throw IOException("PDF has no pages")
            nb.sourcePdf = SOURCE_NAME
            store.save(nb, force = true)
            return nb
        } catch (t: Throwable) {
            dir.deleteRecursively()
            throw t
        }
    }
}
