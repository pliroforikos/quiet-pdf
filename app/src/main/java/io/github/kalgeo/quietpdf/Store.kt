// SPDX-License-Identifier: GPL-3.0-only

package io.github.kalgeo.quietpdf

import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

data class Recent(val uri: Uri, val name: String)

/**
 * A place in a document: the page at the top of the screen and how far into it the screen
 * starts, as a fraction of the page's height (so it means the same at any screen width).
 */
data class Position(val page: Int, val fraction: Float)

/**
 * Small persistent settings: night mode, recent files, where reading stopped in each file and
 * each file's bookmarks.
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

    fun bookmarks(fileId: String): List<Position> = bookmarks[fileId].orEmpty()

    /** Bookmarks [position]'s page, replacing any bookmark already on it. */
    fun addBookmark(fileId: String, position: Position) {
        val list = bookmarks(fileId).filter { it.page != position.page } + position
        bookmarks[fileId] = list.sortedBy { it.page }
        writeBookmarks()
    }

    fun removeBookmark(fileId: String, page: Int) {
        val list = bookmarks(fileId).filter { it.page != page }
        if (list.isEmpty()) bookmarks.remove(fileId) else bookmarks[fileId] = list
        writeBookmarks()
    }

    private fun writeBookmarks() {
        val json = JSONObject()
        for ((id, list) in bookmarks) {
            val array = JSONArray()
            list.forEach { array.put(JSONArray().put(it.page).put(it.fraction.toDouble())) }
            json.put(id, array)
        }
        prefs.edit { putString("bookmarks", json.toString()) }
    }

    private fun loadBookmarks(): HashMap<String, List<Position>> {
        val map = HashMap<String, List<Position>>()
        try {
            val json = JSONObject(prefs.getString("bookmarks", "{}") ?: "{}")
            for (id in json.keys()) {
                val array = json.getJSONArray(id)
                map[id] = List(array.length()) { i ->
                    val entry = array.getJSONArray(i)
                    Position(entry.getInt(0), entry.getDouble(1).toFloat())
                }
            }
        } catch (e: Exception) {
            // Unreadable: start with no bookmarks.
        }
        return map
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

    fun recents(): List<Recent> = try {
        val array = JSONArray(prefs.getString("recents", "[]"))
        List(array.length()) { i ->
            val o = array.getJSONObject(i)
            Recent(Uri.parse(o.getString("uri")), o.getString("name"))
        }
    } catch (e: Exception) {
        emptyList()
    }

    /** Moves [recent] to the top of the list; returns the entries that fell off the end. */
    fun addRecent(recent: Recent): List<Recent> {
        val all = listOf(recent) + recents().filter { it.uri != recent.uri }
        write(all.take(MAX_RECENTS))
        return all.drop(MAX_RECENTS)
    }

    fun removeRecent(uri: Uri) = write(recents().filter { it.uri != uri })

    private fun write(list: List<Recent>) {
        val array = JSONArray()
        list.forEach { array.put(JSONObject().put("uri", it.uri.toString()).put("name", it.name)) }
        prefs.edit { putString("recents", array.toString()) }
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
        private const val MAX_RECENTS = 20
        private const val MAX_POSITIONS = 500

        private var instance: Store? = null

        /** The process's one [Store]. */
        fun get(context: Context): Store =
            instance ?: Store(context.applicationContext).also { instance = it }
    }
}
