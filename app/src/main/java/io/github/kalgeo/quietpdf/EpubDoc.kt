// SPDX-License-Identifier: GPL-3.0-only

package io.github.kalgeo.quietpdf

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.InputStream
import java.net.URI
import java.util.UUID
import java.util.zip.ZipFile

/**
 * An open EPUB: a zip of XHTML chapters, read in place (nothing is extracted to disk).
 *
 * [spine] is the reading order; a [Position]'s page is an index into it, and its fraction how
 * far down that chapter. Entries are read by name, so a crafted path cannot reach anything
 * outside the zip. The XML parser does not fetch DTDs or external entities.
 */
class EpubDoc private constructor(
    private val zip: ZipFile,
    /** The file the zip is read from: the app's own copy, made for this reading or kept by the library. */
    val file: File,
    /** Whether [file] is a copy made just for this reading, deleted on [close]. */
    private val temporary: Boolean,
    val fileId: String,
    val title: String?,
    val spine: List<Chapter>,
    val toc: List<TocEntry>,
    private val coverPath: String?,
) {
    /** A spine item: its path inside the zip, and its title from the table of contents, if any. */
    class Chapter(val path: String, val title: String?)

    /** A table of contents entry: the chapter it points into, and the anchor inside it, if any. */
    class TocEntry(val title: String, val chapter: Int, val fragment: String?, val depth: Int)

    /** The spine index of the chapter at zip path [path], or -1. */
    fun chapterOf(path: String): Int = spine.indexOfFirst { it.path == path }

    /** The entry at zip path [path], or null if there is none. The caller closes it. */
    fun open(path: String): InputStream? {
        val entry = zip.getEntry(path) ?: return null
        if (entry.isDirectory) return null
        return zip.getInputStream(entry)
    }

    /** The uncompressed size of the entry at [path], or -1 if unknown or absent. */
    fun size(path: String): Long = zip.getEntry(path)?.size ?: -1L

    /** The book's cover, scaled to [width] pixels wide; null if it has none or it can't be read. */
    fun cover(width: Int): Bitmap? {
        val path = coverPath ?: return null
        if (size(path) > MAX_IMAGE_BYTES) return null
        return try {
            val bytes = open(path)?.use { it.readBytes() } ?: return null
            val full = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            if (full.width <= width) return full
            Bitmap.createScaledBitmap(full, width, (full.height.toLong() * width / full.width).toInt().coerceAtLeast(1), true)
        } catch (e: Exception) {
            null
        }
    }

    fun close() {
        try {
            zip.close()
        } catch (e: Exception) {
            // Nothing left to do.
        }
        if (temporary) file.delete()
    }

    companion object {
        private const val CONTAINER = "META-INF/container.xml"
        private const val ENCRYPTION = "META-INF/encryption.xml"
        private const val MAX_XML_BYTES = 4L * 1024 * 1024
        private const val MAX_IMAGE_BYTES = 20L * 1024 * 1024

        /** Whether this process has cleared the cache of earlier processes' copies. */
        private var cleaned = false

        /** Font obfuscation (IDPF and Adobe) is not copy protection: such books open fine. */
        private val FONT_OBFUSCATION = setOf(
            "http://www.idpf.org/2008/embedding",
            "http://ns.adobe.com/pdf/enc#RC",
        )

        /**
         * Opens the EPUB at [uri]. A content URI is first copied into the app's cache, since a
         * zip needs a file it can seek in; the app's own files are read where they are.
         */
        suspend fun open(context: Context, uri: Uri): EpubDoc = withContext(Dispatchers.IO) {
            val local = uri.scheme == ContentResolver.SCHEME_FILE
            val file = if (local) {
                File(requireNotNull(uri.path))
            } else {
                val dir = File(context.cacheDir, "epub").apply { mkdirs() }
                // Copies left by a process that was killed while reading: nothing of this
                // process can be using them yet, since this is its first EPUB.
                synchronized(this@Companion) {
                    if (!cleaned) {
                        dir.listFiles()?.forEach { it.delete() }
                        cleaned = true
                    }
                }
                val copy = File(dir, UUID.randomUUID().toString())
                try {
                    val input = context.contentResolver.openInputStream(uri) ?: throw OpenException(OpenException.Reason.NoAccess)
                    input.use { source -> copy.outputStream().use { source.copyTo(it) } }
                } catch (e: OpenException) {
                    copy.delete()
                    throw e
                } catch (e: Exception) {
                    copy.delete()
                    throw OpenException(OpenException.Reason.NoAccess)
                }
                copy
            }
            try {
                read(file, temporary = !local)
            } catch (e: Exception) {
                if (!local) file.delete()
                throw e as? OpenException ?: OpenException(OpenException.Reason.Invalid)
            }
        }

        private fun read(file: File, temporary: Boolean): EpubDoc {
            val fileId = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { PdfDoc.fingerprint(it) }
                ?: "file:${file.name}"
            val zip = try {
                ZipFile(file)
            } catch (e: Exception) {
                throw OpenException(OpenException.Reason.Invalid)
            }
            try {
                if (isDrmProtected(zip)) throw OpenException(OpenException.Reason.Drm)

                val opfPath = zip.parse(CONTAINER) { p ->
                    var path: String? = null
                    p.forEachStart { if (it.name == "rootfile" && path == null) path = it.attr("full-path") }
                    path
                } ?: throw OpenException(OpenException.Reason.Invalid)

                val opf = zip.parse(opfPath) { readOpf(it, opfPath) } ?: throw OpenException(OpenException.Reason.Invalid)
                val spinePaths = opf.spine.mapNotNull { opf.manifest[it]?.path }.distinct()
                if (spinePaths.isEmpty()) throw OpenException(OpenException.Reason.Invalid)

                val tocRaw = opf.navPath?.let { nav -> zip.parse(nav, relaxed = true) { readNav(it, nav) } }
                    ?.takeIf { it.isNotEmpty() }
                    ?: opf.ncxPath?.let { ncx -> zip.parse(ncx, relaxed = true) { readNcx(it, ncx) } }
                    ?: emptyList()
                val toc = tocRaw.mapNotNull { (title, target, depth) ->
                    val (path, fragment) = splitFragment(target)
                    val chapter = spinePaths.indexOf(path)
                    if (chapter < 0) null else TocEntry(title, chapter, fragment, depth)
                }
                val spine = spinePaths.mapIndexed { i, path ->
                    Chapter(path, toc.firstOrNull { it.chapter == i }?.title)
                }
                return EpubDoc(zip, file, temporary, fileId, opf.title, spine, toc, opf.coverPath)
            } catch (e: Exception) {
                zip.close()
                throw e
            }
        }

        /** Whether any content other than fonts is encrypted: then the book has DRM. */
        private fun isDrmProtected(zip: ZipFile): Boolean {
            if (zip.getEntry("META-INF/rights.xml") != null) return true
            if (zip.getEntry(ENCRYPTION) == null) return false
            val algorithms = zip.parse(ENCRYPTION) { p ->
                val found = mutableListOf<String>()
                p.forEachStart { if (it.name == "EncryptionMethod") found += it.attr("Algorithm").orEmpty() }
                found
            } ?: return false
            return algorithms.any { it !in FONT_OBFUSCATION }
        }

        private class Item(val path: String, val mediaType: String, val properties: String)
        private class Opf(
            val title: String?,
            val manifest: Map<String, Item>,
            val spine: List<String>,
            val navPath: String?,
            val ncxPath: String?,
            val coverPath: String?,
        )

        private fun readOpf(p: XmlPullParser, opfPath: String): Opf {
            var title: String? = null
            var coverId: String? = null
            var tocId: String? = null
            val manifest = LinkedHashMap<String, Item>()
            val spine = mutableListOf<String>()
            p.forEachStart {
                when (it.name) {
                    "title" -> if (title == null) title = it.nextText().trim().ifEmpty { null }
                    "meta" -> if (it.attr("name") == "cover") coverId = it.attr("content")
                    "item" -> {
                        val id = it.attr("id") ?: return@forEachStart
                        val href = it.attr("href") ?: return@forEachStart
                        manifest[id] = Item(resolve(opfPath, href), it.attr("media-type").orEmpty(), it.attr("properties").orEmpty())
                    }
                    "spine" -> tocId = it.attr("toc")
                    "itemref" -> it.attr("idref")?.let(spine::add)
                }
            }
            val items = manifest.values
            val cover = items.firstOrNull { "cover-image" in it.properties.split(' ') }?.path
                ?: coverId?.let { manifest[it]?.path }
                ?: items.firstOrNull { it.mediaType.startsWith("image/") && "cover" in it.path.lowercase() }?.path
            return Opf(
                title = title,
                manifest = manifest,
                spine = spine,
                navPath = items.firstOrNull { "nav" in it.properties.split(' ') }?.path,
                ncxPath = tocId?.let { manifest[it]?.path }
                    ?: items.firstOrNull { it.mediaType == "application/x-dtbncx+xml" }?.path,
                coverPath = cover,
            )
        }

        /** EPUB 3: the `<nav epub:type="toc">` list of the navigation document. */
        private fun readNav(p: XmlPullParser, navPath: String): List<Triple<String, String, Int>> {
            val out = mutableListOf<Triple<String, String, Int>>()
            var inToc = false
            var tocDepth = 0
            var listDepth = 0
            while (true) {
                when (p.next()) {
                    XmlPullParser.END_DOCUMENT -> return out
                    XmlPullParser.START_TAG -> when (p.name) {
                        "nav" -> if (!inToc && p.attrAnyNs("type")?.split(' ')?.contains("toc") == true) {
                            inToc = true
                            tocDepth = p.depth
                        }
                        "ol" -> if (inToc) listDepth++
                        "a" -> if (inToc) {
                            val href = p.attr("href")
                            val text = p.collectText().trim().replace(Regex("\\s+"), " ")
                            if (href != null && text.isNotEmpty()) out += Triple(text, resolve(navPath, href), (listDepth - 1).coerceAtLeast(0))
                        }
                    }
                    XmlPullParser.END_TAG -> when (p.name) {
                        "ol" -> if (inToc) listDepth--
                        "nav" -> if (inToc && p.depth == tocDepth) return out
                    }
                }
            }
        }

        /** EPUB 2: the navPoints of the NCX file. */
        private fun readNcx(p: XmlPullParser, ncxPath: String): List<Triple<String, String, Int>> {
            val out = mutableListOf<Triple<String, String, Int>>()
            var depth = 0
            var label: String? = null
            while (true) {
                when (p.next()) {
                    XmlPullParser.END_DOCUMENT -> return out
                    XmlPullParser.START_TAG -> when (p.name) {
                        "navPoint" -> {
                            depth++
                            label = null
                        }
                        "text" -> if (label == null) label = p.nextText().trim()
                        "content" -> {
                            val src = p.attr("src")
                            val text = label
                            if (src != null && !text.isNullOrEmpty()) out += Triple(text, resolve(ncxPath, src), depth - 1)
                        }
                    }
                    XmlPullParser.END_TAG -> if (p.name == "navPoint") depth--
                }
            }
        }

        /**
         * [href] (relative to the document at [base], both zip paths) as a zip path, with any
         * fragment kept. Percent-escapes are decoded; ".." cannot climb above the zip's root.
         */
        fun resolve(base: String, href: String): String = try {
            val resolved = URI("file", null, "/$base", null).resolve(URI(href.replace(" ", "%20")))
            val path = resolved.path.orEmpty().trimStart('/')
            if (resolved.fragment != null) "$path#${resolved.fragment}" else path
        } catch (e: Exception) {
            href
        }

        fun splitFragment(target: String): Pair<String, String?> {
            val i = target.indexOf('#')
            return if (i < 0) target to null else target.substring(0, i) to target.substring(i + 1).ifEmpty { null }
        }

        /** Parses the XML entry at [path] with [block]; null if absent, too large or unreadable. */
        private fun <T> ZipFile.parse(path: String, relaxed: Boolean = false, block: (XmlPullParser) -> T?): T? {
            val entry = getEntry(path) ?: return null
            if (entry.size > MAX_XML_BYTES) return null
            return try {
                getInputStream(entry).use { input ->
                    val p = Xml.newPullParser()
                    p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
                    // Tolerates HTML entities such as &nbsp; in navigation documents.
                    if (relaxed) try {
                        p.setFeature("http://xmlpull.org/v1/doc/features.html#relaxed", true)
                    } catch (e: Exception) {
                        // Not supported: parse strictly.
                    }
                    p.setInput(input, null)
                    block(p)
                }
            } catch (e: Exception) {
                null
            }
        }

        private fun XmlPullParser.forEachStart(block: (XmlPullParser) -> Unit) {
            while (true) {
                when (next()) {
                    XmlPullParser.END_DOCUMENT -> return
                    XmlPullParser.START_TAG -> block(this)
                }
            }
        }

        private fun XmlPullParser.attr(name: String): String? = getAttributeValue(null, name)

        /** An attribute by local name in any namespace (epub:type). */
        private fun XmlPullParser.attrAnyNs(name: String): String? {
            for (i in 0 until attributeCount) if (getAttributeName(i) == name) return getAttributeValue(i)
            return null
        }

        /** All the text inside the current element, its children's included; leaves the parser on its end tag. */
        private fun XmlPullParser.collectText(): String {
            val sb = StringBuilder()
            var level = 1
            while (level > 0) {
                when (next()) {
                    XmlPullParser.START_TAG -> level++
                    XmlPullParser.END_TAG -> level--
                    XmlPullParser.TEXT -> sb.append(text)
                    XmlPullParser.END_DOCUMENT -> return sb.toString()
                }
            }
            return sb.toString()
        }
    }
}
