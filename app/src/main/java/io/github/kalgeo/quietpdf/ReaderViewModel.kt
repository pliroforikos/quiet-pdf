// SPDX-License-Identifier: GPL-3.0-only

package io.github.kalgeo.quietpdf

import android.app.Application
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Screen {
    data object Home : Screen
    data object Loading : Screen

    /**
     * A protected PDF waits for its password; [wrong] after a password that did not open it.
     * [startAt] is where the open was asked to start, kept for when the password is given.
     */
    class Password(
        val uri: Uri,
        val name: String,
        val external: Boolean,
        val wrong: Boolean,
        val startAt: Position?,
    ) : Screen

    /** A document being read, PDF or EPUB. */
    sealed class Open(
        val uri: Uri,
        val name: String,
        /** Where to open: where reading stopped last time, or the bookmark it was opened at. */
        val start: Position,
        /** Opened from another app: Back returns there instead of to our home screen. */
        val external: Boolean,
    ) : Screen {
        abstract val fileId: String
        abstract val kind: DocKind
        /** Pages in a PDF, chapters in an EPUB: what a [Position]'s page counts. */
        abstract val units: Int
        /** A local copy of the file, when the app has one; the library copies from it. */
        abstract val localCopy: java.io.File?
        abstract fun close()
    }

    class Reader(val doc: PdfDoc, uri: Uri, name: String, start: Position, external: Boolean) :
        Open(uri, name, start, external) {
        override val fileId get() = doc.fileId
        override val kind get() = DocKind.Pdf
        override val units get() = doc.pageCount
        override val localCopy get() = doc.copy
        override fun close() = doc.close()
    }

    class EpubReader(val doc: EpubDoc, uri: Uri, name: String, start: Position, external: Boolean) :
        Open(uri, name, start, external) {
        override val fileId get() = doc.fileId
        override val kind get() = DocKind.Epub
        override val units get() = doc.spine.size
        override val localCopy get() = doc.file
        override fun close() = doc.close()
    }
}

/** A book on the library shelf, with the bookmark it opens at: the one added last. */
class ShelfItem(val book: Book, val latest: Bookmark)

class ReaderViewModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    private val store = Store.get(app)
    private val files = LibraryFiles(app)
    private val resolver get() = getApplication<Application>().contentResolver

    private var current: Screen by mutableStateOf(Screen.Home)
    var screen: Screen
        get() = current
        private set(value) {
            current = value
            // Android may stop the app in the background to free memory. The open document is
            // remembered across that, so coming back opens it again instead of the library.
            when (value) {
                is Screen.Open -> keepOpen(value.uri, value.external, value.name)
                is Screen.Password -> keepOpen(value.uri, value.external, value.name)
                Screen.Home -> saved.remove<Uri>(KEY_URI)
                Screen.Loading -> {}
            }
        }
    /** The library: books with bookmarks, the most recently bookmarked first. */
    var shelf by mutableStateOf<List<ShelfItem>>(emptyList())
        private set
    var nightMode by mutableStateOf(store.nightMode)
        private set
    var defaultCardDismissed by mutableStateOf(store.defaultCardDismissed)
        private set
    /** The open document's bookmarks, in page order. */
    var bookmarks by mutableStateOf<List<Bookmark>>(emptyList())
        private set
    /** String resource of an error to show once, or null. */
    var error by mutableStateOf<Int?>(null)
        private set

    private var loadJob: Job? = null
    /** Books being added to the library (cover, copy or permission), by file id. */
    private val adding = HashSet<String>()

    init {
        // Builds before 1.1 kept a permission for every recent file; the library replaced that
        // list, so give back the ones no book uses.
        val used = store.library().map { it.uri }.toSet()
        store.takeLegacyRecents().filter { it !in used }.forEach(::release)
        pruneLibrary()
        shelf = loadShelf()
        // Back after Android stopped the app: reopen what was open (at the saved position; a
        // protected PDF asks for its password again, since that is never kept).
        saved.get<Uri>(KEY_URI)?.let {
            open(it, saved[KEY_EXTERNAL] ?: false, name = saved[KEY_NAME], restoring = true)
        }
    }

    private fun keepOpen(uri: Uri, external: Boolean, name: String) {
        saved[KEY_URI] = uri
        saved[KEY_EXTERNAL] = external
        saved[KEY_NAME] = name
    }

    /**
     * Opens [uri]. [name] overrides the name the file's provider gives (the library knows its
     * books' names; its own copies have none). [startAt] overrides where reading stopped.
     * [password] opens a protected PDF. [restoring]: reopening after the app was stopped; if
     * that fails, go back to the library quietly.
     */
    fun open(
        uri: Uri,
        external: Boolean = false,
        name: String? = null,
        startAt: Position? = null,
        password: String? = null,
        restoring: Boolean = false,
    ) {
        if ((screen as? Screen.Open)?.uri == uri) return
        closeDocument()
        screen = Screen.Loading
        loadJob = viewModelScope.launch {
            val title = name ?: withContext(Dispatchers.IO) { displayName(uri) }
            try {
                val app = getApplication<Application>()
                val kind = withContext(Dispatchers.IO) { sniffKind(uri) }
                // A load can be cancelled (another file opened meanwhile). Let the open finish
                // regardless, so its document is never dropped unclosed, then close it here.
                val opened: Screen.Open = withContext(NonCancellable) {
                    when (kind) {
                        DocKind.Pdf -> {
                            val doc = PdfDoc.open(app, uri, password)
                            val start = startFor(doc.fileId, doc.pageCount, uri, startAt)
                            doc.loadSizesFrom(start.page)
                            Screen.Reader(doc, uri, title, start, external)
                        }
                        DocKind.Epub -> {
                            val doc = EpubDoc.open(app, uri)
                            // An EPUB's own title reads better than its file name.
                            val bookTitle = name ?: doc.title ?: title
                            Screen.EpubReader(doc, uri, bookTitle, startFor(doc.fileId, doc.spine.size, uri, startAt), external)
                        }
                    }
                }
                if (!isActive) {
                    opened.close()
                    return@launch
                }
                bookmarks = loadBookmarks(opened)
                screen = opened
                // Bookmarks from before the library existed: put their book on the shelf now.
                if (bookmarks.isNotEmpty() && store.book(opened.fileId) == null) addToLibrary(opened)
            } catch (e: OpenException) {
                if (e.reason == OpenException.Reason.Protected && PdfDoc.canOpenProtected) {
                    screen = Screen.Password(uri, title, external, wrong = password != null, startAt = startAt)
                    return@launch
                }
                screen = Screen.Home
                if (!restoring) error = when (e.reason) {
                    OpenException.Reason.NoAccess -> R.string.error_access
                    OpenException.Reason.Protected -> R.string.error_protected
                    OpenException.Reason.Drm -> R.string.error_drm
                    OpenException.Reason.Invalid -> R.string.error_open
                }
            }
        }
    }

    /** Where to start reading a document of [units] pages or chapters: [startAt], or where it stopped. */
    private fun startFor(fileId: String, units: Int, uri: Uri, startAt: Position?): Position {
        val saved = startAt ?: store.position(fileId) ?: Position(store.takeLegacyPage(uri) ?: 0, 0f)
        return saved.copy(page = saved.page.coerceIn(0, units - 1))
    }

    /**
     * Whether [uri] holds a PDF or an EPUB, from its first bytes (a PDF starts "%PDF", an EPUB is
     * a zip, "PK"), else from the type its provider gives. Unreadable: PDF, whose open reports it.
     */
    private fun sniffKind(uri: Uri): DocKind {
        try {
            resolver.openInputStream(uri)?.use { input ->
                val head = ByteArray(4)
                val n = input.read(head)
                if (n >= 2 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) return DocKind.Epub
                if (n >= 4 && String(head, Charsets.ISO_8859_1) == "%PDF") return DocKind.Pdf
            }
        } catch (e: Exception) {
            // Fall back on the type.
        }
        val type = try {
            resolver.getType(uri)
        } catch (e: Exception) {
            null
        }
        return if (type == "application/epub+zip") DocKind.Epub else DocKind.Pdf
    }

    /** Opens a book from the library at the bookmark added last. */
    fun openBook(item: ShelfItem) = open(item.book.uri, name = item.book.name, startAt = item.latest.position)

    fun cancelPassword() {
        if (screen is Screen.Password) screen = Screen.Home
    }

    fun closeDocument() {
        loadJob?.cancel()
        (screen as? Screen.Open)?.close()
        screen = Screen.Home
        pruneLibrary()
        shelf = loadShelf()
    }

    fun savePosition(open: Screen.Open, position: Position) = store.savePosition(open.fileId, position)

    /** EPUB text size, in percent of the book's own. */
    var textZoom by mutableStateOf(store.textZoom)
        private set

    fun changeTextZoom(percent: Int) {
        textZoom = percent.coerceIn(MIN_TEXT_ZOOM, MAX_TEXT_ZOOM)
        store.textZoom = textZoom
    }

    /**
     * Reloads what another window of the app may have changed meanwhile (the library, night
     * mode, this document's bookmarks). Called whenever this window comes back to the front.
     */
    fun refresh() {
        nightMode = store.nightMode
        (screen as? Screen.Open)?.let { bookmarks = loadBookmarks(it) }
        shelf = loadShelf()
    }

    fun addBookmark(reader: Screen.Open, position: Position) =
        restoreBookmark(reader, Bookmark(position, System.currentTimeMillis()))

    /** Adds [bookmark] as it was (its time included): adding, or undoing a removal. */
    fun restoreBookmark(reader: Screen.Open, bookmark: Bookmark) {
        store.addBookmark(reader.fileId, bookmark)
        bookmarks = loadBookmarks(reader)
        if (store.book(reader.fileId) == null) addToLibrary(reader)
    }

    /**
     * Removes the bookmark on [page]. A book left without bookmarks leaves the library once it
     * is closed, not now, so that the removal can still be undone.
     */
    fun removeBookmark(reader: Screen.Open, page: Int) {
        store.removeBookmark(reader.fileId, page)
        bookmarks = loadBookmarks(reader)
    }

    /** Takes a book off the shelf, with its bookmarks. */
    fun removeFromLibrary(book: Book) {
        store.removeAllBookmarks(book.fileId)
        dropBook(book)
        shelf = loadShelf()
    }

    /** Leaves out pages the document doesn't have (two files can share an id, rarely). */
    private fun loadBookmarks(open: Screen.Open) = store.bookmarks(open.fileId).filter { it.page in 0 until open.units }

    private fun loadShelf(): List<ShelfItem> =
        store.library().mapNotNull { book ->
            val latest = store.bookmarks(book.fileId)
                .maxWithOrNull(compareBy<Bookmark>({ it.time }, { it.page })) ?: return@mapNotNull null
            ShelfItem(book, latest)
        }.sortedByDescending { it.latest.time }

    /**
     * Puts the open document on the shelf: saves its cover, and makes sure it can be opened
     * again later, with a lasting permission for its URI or, where the app that shared it
     * allows none, a copy of the file.
     */
    private fun addToLibrary(reader: Screen.Open) {
        val id = reader.fileId
        val kind = reader.kind
        val units = reader.units
        if (!adding.add(id)) return
        viewModelScope.launch {
            try {
                val cover = when (reader) {
                    is Screen.Reader -> reader.doc.render(0, COVER_WIDTH_PX)
                    is Screen.EpubReader -> withContext(Dispatchers.IO) { reader.doc.cover(COVER_WIDTH_PX) }
                }
                val book = withContext(Dispatchers.IO) {
                    cover?.let { files.saveCover(id, it) }
                    when {
                        reader.uri.scheme == ContentResolver.SCHEME_FILE ->
                            Book(id, reader.uri, reader.name, units, copied = true, kind = kind)
                        keepPermission(reader.uri) ->
                            Book(id, reader.uri, reader.name, units, copied = false, kind = kind)
                        else -> files.copyBook(id, kind, reader.localCopy, reader.uri)?.let {
                            Book(id, Uri.fromFile(it), reader.name, units, copied = true, kind = kind)
                        }
                    }
                }
                if (book != null) store.putBook(book)
                shelf = loadShelf()
            } finally {
                adding.remove(id)
            }
        }
    }

    /** Library books left without bookmarks, except the one open now (its removal may be undone). */
    private fun pruneLibrary() {
        val open = (screen as? Screen.Open)?.fileId
        store.library()
            .filter { it.fileId != open && store.bookmarks(it.fileId).isEmpty() }
            .forEach(::dropBook)
    }

    private fun dropBook(book: Book) {
        store.removeBook(book.fileId)
        if (book.copied) files.deleteCopy(book.fileId) else release(book.uri)
        files.deleteCover(book.fileId)
    }

    fun toggleNightMode() {
        nightMode = !nightMode
        store.nightMode = nightMode
    }

    fun dismissDefaultCard() {
        defaultCardDismissed = true
        store.defaultCardDismissed = true
    }

    fun clearError() {
        error = null
    }

    override fun onCleared() {
        (screen as? Screen.Open)?.close()
    }

    private fun keepPermission(uri: Uri): Boolean = try {
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        true
    } catch (e: SecurityException) {
        false
    }

    private fun release(uri: Uri) {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return
        try {
            resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: SecurityException) {
            // Already gone.
        }
    }

    private fun displayName(uri: Uri): String {
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.let { return it }
            }
        } catch (e: Exception) {
            // Fall through to the URI's last segment.
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "PDF"
    }

    private companion object {
        /** Covers are shown about 160 dp wide: enough pixels for a sharp one on most phones. */
        const val COVER_WIDTH_PX = 480
        const val MIN_TEXT_ZOOM = 70
        const val MAX_TEXT_ZOOM = 220
        const val KEY_URI = "open_uri"
        const val KEY_EXTERNAL = "open_external"
        const val KEY_NAME = "open_name"
    }
}
