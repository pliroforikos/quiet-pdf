// SPDX-License-Identifier: GPL-3.0-only

package io.github.kalgeo.quietpdf

import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

/**
 * A place in a document: the page at the top of the screen and how far into it the screen
 * starts, as a fraction of the page's height (so it means the same at any screen width).
 */
data class Position(val page: Int, val fraction: Float)

/** A bookmarked place, and when it was added (milliseconds; 0 for bookmarks from before 1.1). */
data class Bookmark(val position: Position, val time: Long) {
    val page get() = position.page
}

/** What kind of document a file is. */
enum class DocKind { Pdf, Epub }

/**
 * A book on the library shelf: a file that has bookmarks, and how to open it again.
 * [uri] is either a URI the app holds a lasting permission for, or (when [copied]) the app's
 * own copy of the file, kept because the app that shared it gave only passing access.
 */
data class Book(
    val fileId: String,
    val uri: Uri,
    val name: String,
    /** Pages in a PDF, chapters in an EPUB. */
    val pageCount: Int,
    val copied: Boolean,
    val kind: DocKind = DocKind.Pdf,
)

/**
 * Small persistent settings: night mode, where reading stopped in each file, each file's
 * bookmarks and the library of books that have bookmarks.
 *
 * One per process ([get]): positions and bookmarks are kept in memory and written out whole,
 * so with one copy per window (the app opened from the launcher, and again by another app
 * opening a PDF) each window would write its stale copy over what the other had saved.
 * Used on the main thread only.
 */
class Store private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("reader", Context.MODE_PRIVATE)

    /** Reading positions by file id ([PdfDoc.fileId]), least recently saved first. */
    private val positions = loadPositions()

    var nightMode: Boolean
        get() = prefs.getBoolean("night", false)
        set(value) = prefs.edit { putBoolean("night", value) }

    /** EPUB text size, in percent of the book's own. */
    var textZoom: Int
        get() = prefs.getInt("textZoom", 100)
        set(value) = prefs.edit { putInt("textZoom", value) }

    /** The "open PDFs here" card was closed with its ✕: it does not come back. */
    var defaultCardDismissed: Boolean
        get() = prefs.getBoolean("default_card_dismissed", false)
        set(value) = prefs.edit { putBoolean("default_card_dismissed", value) }

    fun position(fileId: String): Position? = positions[fileId]

    fun savePosition(fileId: String, position: Position) {
        if (positions[fileId] == position) return
        positions.remove(fileId) // re-insert, so the map stays ordered by last save
        positions[fileId] = position
        while (positions.size > MAX_POSITIONS) positions.remove(positions.keys.first())
        val array = JSONArray()
        for ((id, p) in positions) array.put(JSONArray().put(id).put(p.page).put(p.fraction.toDouble()))
        prefs.edit { putString("positions", array.toString()) }
    }

    /**
     * Bookmarks by file id ([PdfDoc.fileId]), each file's in page order, at most one per page.
     * Unlike reading positions they are never dropped to make room: the reader put them there.
     */
    private val bookmarks = loadBookmarks()

    fun bookmarks(fileId: String): List<Bookmark> = bookmarks[fileId].orEmpty()

    /** Adds [bookmark], replacing any bookmark already on its page. */
    fun addBookmark(fileId: String, bookmark: Bookmark) {
        val list = bookmarks(fileId).filter { it.page != bookmark.page } + bookmark
        bookmarks[fileId] = list.sortedBy { it.page }
        writeBookmarks()
    }

    fun removeBookmark(fileId: String, page: Int) {
        val list = bookmarks(fileId).filter { it.page != page }
        if (list.isEmpty()) bookmarks.remove(fileId) else bookmarks[fileId] = list
        writeBookmarks()
    }

    fun removeAllBookmarks(fileId: String) {
        if (bookmarks.remove(fileId) != null) writeBookmarks()
    }

    private fun writeBookmarks() {
        val json = JSONObject()
        for ((id, list) in bookmarks) {
            val array = JSONArray()
            list.forEach {
                array.put(JSONArray().put(it.page).put(it.position.fraction.toDouble()).put(it.time))
            }
            json.put(id, array)
        }
        prefs.edit { putString("bookmarks", json.toString()) }
    }

    private fun loadBookmarks(): HashMap<String, List<Bookmark>> {
        val map = HashMap<String, List<Bookmark>>()
        try {
            val json = JSONObject(prefs.getString("bookmarks", "{}") ?: "{}")
            for (id in json.keys()) {
                val array = json.getJSONArray(id)
                map[id] = List(array.length()) { i ->
                    val entry = array.getJSONArray(i)
                    // Bookmarks saved before times were kept have two entries, not three.
                    Bookmark(Position(entry.getInt(0), entry.getDouble(1).toFloat()), entry.optLong(2, 0L))
                }
            }
        } catch (e: Exception) {
            // Unreadable: start with no bookmarks.
        }
        return map
    }

    /** The library's books by file id. */
    private val library = loadLibrary()

    fun library(): List<Book> = library.values.toList()

    fun book(fileId: String): Book? = library[fileId]

    fun putBook(book: Book) {
        library[book.fileId] = book
        writeLibrary()
    }

    fun removeBook(fileId: String) {
        if (library.remove(fileId) != null) writeLibrary()
    }

    private fun writeLibrary() {
        val array = JSONArray()
        for (b in library.values) {
            array.put(
                JSONObject()
                    .put("id", b.fileId)
                    .put("uri", b.uri.toString())
                    .put("name", b.name)
                    .put("pages", b.pageCount)
                    .put("copied", b.copied)
                    .put("kind", b.kind.name)
            )
        }
        prefs.edit { putString("library", array.toString()) }
    }

    private fun loadLibrary(): LinkedHashMap<String, Book> {
        val map = LinkedHashMap<String, Book>()
        try {
            val array = JSONArray(prefs.getString("library", "[]"))
            for (i in 0 until array.length()) {
                val o = array.getJSONObject(i)
                val book = Book(
                    fileId = o.getString("id"),
                    uri = Uri.parse(o.getString("uri")),
                    name = o.getString("name"),
                    pageCount = o.getInt("pages"),
                    copied = o.optBoolean("copied"),
                    kind = DocKind.entries.firstOrNull { it.name == o.optString("kind") } ?: DocKind.Pdf,
                )
                map[book.fileId] = book
            }
        } catch (e: Exception) {
            // Unreadable: start with an empty library.
        }
        return map
    }

    /**
     * The recent-files list of builds before 1.1, which had no library, as URIs the app may
     * still hold a lasting permission for. Returned once, then forgotten.
     */
    fun takeLegacyRecents(): List<Uri> {
        val json = prefs.getString("recents", null) ?: return emptyList()
        prefs.edit { remove("recents") }
        return try {
            val array = JSONArray(json)
            List(array.length()) { i -> Uri.parse(array.getJSONObject(i).getString("uri")) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * The page saved for [uri] by the first builds, which remembered a page per URI rather
     * than a position per file. Returned once, then forgotten.
     */
    fun takeLegacyPage(uri: Uri): Int? {
        val key = "page:$uri"
        if (!prefs.contains(key)) return null
        val page = prefs.getInt(key, 0)
        prefs.edit { remove(key) }
        return page
    }

    private fun loadPositions(): LinkedHashMap<String, Position> {
        val map = LinkedHashMap<String, Position>()
        try {
            val array = JSONArray(prefs.getString("positions", "[]"))
            for (i in 0 until array.length()) {
                val entry = array.getJSONArray(i)
                map[entry.getString(0)] = Position(entry.getInt(1), entry.getDouble(2).toFloat())
            }
        } catch (e: Exception) {
            // Unreadable: start with no saved positions.
        }
        return map
    }

    companion object {
        private const val MAX_POSITIONS = 500

        private var instance: Store? = null

        /** The process's one [Store]. */
        fun get(context: Context): Store =
            instance ?: Store(context.applicationContext).also { instance = it }
    }
}
