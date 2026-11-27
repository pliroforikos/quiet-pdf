// SPDX-License-Identifier: GPL-3.0-only

package io.github.kalgeo.quietpdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File

/**
 * The library's files in the app's private storage: a cover image for each book, and a copy
 * of each book that only allowed passing access. Everything here runs off the main thread,
 * except the deletes, which are quick.
 */
class LibraryFiles(context: Context) {
    private val app = context.applicationContext
    private val covers = File(app.filesDir, "covers")
    private val books = File(app.filesDir, "books")

    fun coverFile(fileId: String) = File(covers, "$fileId.jpg")

    fun saveCover(fileId: String, bitmap: Bitmap) {
        covers.mkdirs()
        val file = coverFile(fileId)
        val temp = File(covers, "$fileId.tmp")
        try {
            temp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            if (!temp.renameTo(file)) temp.delete()
        } catch (e: Exception) {
            temp.delete() // no cover: the shelf shows a plain one instead
        }
    }

    fun loadCover(fileId: String): Bitmap? = try {
        BitmapFactory.decodeFile(coverFile(fileId).path)
    } catch (e: Exception) {
        null
    }

    /**
     * Copies a book into the app's storage: from [copy] (the local copy of a PDF that arrived
     * as a stream) when there is one, else from [uri] while the app can still read it.
     * Returns the copy, or null if the file could not be read or written.
     */
    fun copyBook(fileId: String, kind: DocKind, copy: File?, uri: Uri): File? {
        books.mkdirs()
        val file = File(books, "$fileId.${kind.extension}")
        val temp = File(books, "$fileId.tmp")
        return try {
            val input = copy?.inputStream() ?: app.contentResolver.openInputStream(uri) ?: return null
            input.use { source -> temp.outputStream().use { source.copyTo(it) } }
            if (temp.renameTo(file)) file else null
        } catch (e: Exception) {
            null
        } finally {
            temp.delete()
        }
    }

    fun deleteCopy(fileId: String) {
        DocKind.entries.forEach { File(books, "$fileId.${it.extension}").delete() }
    }

    fun deleteCover(fileId: String) {
        coverFile(fileId).delete()
    }
}

private val DocKind.extension get() = when (this) {
    DocKind.Pdf -> "pdf"
    DocKind.Epub -> "epub"
}
