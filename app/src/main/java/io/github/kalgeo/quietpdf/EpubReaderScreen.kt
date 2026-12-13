// SPDX-License-Identifier: GPL-3.0-only

package io.github.kalgeo.quietpdf

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintManager
import android.view.GestureDetector
import android.view.MotionEvent
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.TextDecrease
import androidx.compose.material.icons.outlined.TextIncrease
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream
import kotlin.math.abs
import kotlin.math.roundToInt

/** The made-up origin chapters are served from: `.invalid` never resolves, so nothing leaves the device. */
private const val HOST = "epub.invalid"
private const val BOOK_PATH = "book"
private const val STYLE_PATH = "/quiet/reader.css"
private const val MAX_CHAPTER_BYTES = 8L * 1024 * 1024

/**
 * Reads an EPUB one chapter at a time in a web view, scrolling down through each chapter.
 * The bars come and go with a tap, as in the PDF reader.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EpubReaderScreen(
    reader: Screen.EpubReader,
    nightMode: Boolean,
    onToggleNightMode: () -> Unit,
    textZoom: Int,
    onTextZoom: (Int) -> Unit,
    onBack: () -> Unit,
    onPositionChanged: (Position) -> Unit,
    bookmarks: List<Bookmark>,
    onAddBookmark: (Position) -> Unit,
    onRemoveBookmark: (chapter: Int) -> Unit,
    onRestoreBookmark: (Bookmark) -> Unit,
) {
    val doc = reader.doc
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val snackbar = remember { SnackbarHostState() }

    // Saveable, so that a recreated activity (theme, language) carries on where the reader was.
    var chapter by rememberSaveable { mutableIntStateOf(reader.start.page) }
    var fraction by rememberSaveable { mutableFloatStateOf(reader.start.fraction) }
    var barsWanted by remember { mutableStateOf(true) }
    var showBookmarks by rememberSaveable { mutableStateOf(false) }
    var showToc by rememberSaveable { mutableStateOf(false) }
    var showTextSize by rememberSaveable { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }

    val loader = remember { ChapterLoader() }
    val printer = remember { ChapterPrinter() }
    loader.onSettled = { fraction = it }
    val night by rememberUpdatedState(nightMode)
    val systemBars = WindowInsets.systemBarsIgnoringVisibility.asPaddingValues()
    val topPad = (systemBars.calculateTopPadding() + 72.dp).value.roundToInt()
    val bottomPad = (systemBars.calculateBottomPadding() + 96.dp).value.roundToInt()

    /** Shows chapter [target]: at [anchor] if given, else [at] of the way down. */
    fun go(target: Int, anchor: String? = null, at: Float = 0f) {
        chapter = target.coerceIn(0, doc.spine.size - 1)
        fraction = if (anchor == null) at else 0f
        loader.load(chapterUrl(doc, chapter, anchor), if (anchor == null) at else null)
    }

    ImmersiveMode(enabled = !barsWanted)
    BackHandler(onBack = onBack)

    // Save where reading is, shortly after each scroll comes to rest, and at once on leaving.
    val savePosition by rememberUpdatedState(onPositionChanged)
    LaunchedEffect(Unit) {
        snapshotFlow { chapter to fraction }.collectLatest { (c, f) ->
            delay(400)
            savePosition(Position(c, f))
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { savePosition(Position(chapter, fraction)) }
    DisposableEffect(Unit) { onDispose { savePosition(Position(chapter, fraction)) } }

    // Night mode or text size changed: lay the chapter out again, staying at the same spot.
    var shownNight by remember { mutableStateOf(nightMode) }
    LaunchedEffect(nightMode) {
        if (nightMode != shownNight) {
            shownNight = nightMode
            loader.reloadIfShown(fraction)
        }
    }
    LaunchedEffect(textZoom) { loader.zoom(textZoom, fraction) }

    val background = if (nightMode) NightPage else Color.White

    Box(Modifier.fillMaxSize().background(background)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                BookWebView(ctx).also { web ->
                    web.setup(
                        doc = doc,
                        css = { readerCss(night, topPad, bottomPad) },
                        textZoom = textZoom,
                        onTap = { barsWanted = !barsWanted },
                        onScrolled = { f, userScroll ->
                            fraction = f
                            if (userScroll) barsWanted = false
                        },
                        isRestoring = { loader.restoring },
                        onLoaded = { loader.onLoaded() },
                        onChapterLink = { target, anchor -> go(target, anchor) },
                        onExternalLink = { uri -> openExternal(ctx, uri) },
                    )
                    loader.attach(web)
                    loader.load(chapterUrl(doc, chapter, null), fraction)
                }
            },
            update = { it.setBackgroundColor(background.toArgb()) },
            onRelease = { web ->
                loader.detach()
                web.destroy()
            },
        )

        AnimatedVisibility(
            visible = barsWanted,
            enter = slideInVertically { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            TopAppBar(
                title = { Text(reader.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                    }
                },
                actions = {
                    // One bookmark per chapter: one tap adds it here, or takes it off.
                    val existing = bookmarks.firstOrNull { it.page == chapter }
                    IconButton(onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        val here = Position(chapter, fraction)
                        scope.launch {
                            snackbar.currentSnackbarData?.dismiss()
                            if (existing == null) {
                                onAddBookmark(here)
                                snackbar.showSnackbar(context.getString(R.string.bookmark_added_chapter, chapter + 1))
                            } else {
                                onRemoveBookmark(existing.page)
                                val result = snackbar.showSnackbar(
                                    context.getString(R.string.bookmark_removed_chapter, chapter + 1),
                                    actionLabel = context.getString(R.string.undo),
                                    duration = SnackbarDuration.Short,
                                )
                                if (result == SnackbarResult.ActionPerformed) onRestoreBookmark(existing)
                            }
                        }
                    }) {
                        Icon(
                            if (existing != null) Icons.Filled.Bookmark else Icons.Outlined.BookmarkAdd,
                            stringResource(if (existing != null) R.string.bookmark_remove else R.string.bookmark_add),
                            tint = if (existing != null) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                        )
                    }
                    IconButton(onClick = { showBookmarks = true }) {
                        Icon(Icons.Outlined.CollectionsBookmark, stringResource(R.string.bookmarks))
                    }
                    IconButton(onClick = { showToc = true }) {
                        Icon(Icons.AutoMirrored.Outlined.List, stringResource(R.string.contents))
                    }
                    IconButton(onClick = onToggleNightMode) {
                        Icon(
                            if (nightMode) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                            stringResource(if (nightMode) R.string.light_mode else R.string.night_mode),
                        )
                    }
                    Box {
                        IconButton(onClick = { showMenu = true }) {
                            Icon(Icons.Filled.MoreVert, stringResource(R.string.more_options))
                        }
                        val chapterName = chapterTitle(doc, chapter)
                        DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.text_size)) },
                                leadingIcon = { Icon(Icons.Outlined.FormatSize, null) },
                                onClick = {
                                    showMenu = false
                                    showTextSize = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.share)) },
                                leadingIcon = { Icon(Icons.Outlined.Share, null) },
                                onClick = {
                                    showMenu = false
                                    scope.launch { shareEpub(context, doc, reader.name) }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.print_chapter)) },
                                leadingIcon = { Icon(Icons.Outlined.Print, null) },
                                onClick = {
                                    showMenu = false
                                    printer.print(context, doc, chapter, "${reader.name} – $chapterName")
                                },
                            )
                        }
                    }
                },
            )
        }

        SnackbarHost(
            snackbar,
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 72.dp),
        )

        AnimatedVisibility(
            visible = barsWanted,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            ChapterBar(
                title = chapterTitle(doc, chapter),
                chapter = chapter,
                count = doc.spine.size,
                progress = fraction,
                onPrevious = { go(chapter - 1) },
                onNext = { go(chapter + 1) },
            )
        }
    }

    if (showBookmarks) {
        BookmarksSheet(
            bookmarks = bookmarks,
            currentPage = chapter,
            title = {
                stringResource(R.string.chapter_at_percent, chapterTitle(doc, it.page), (it.position.fraction * 100).roundToInt())
            },
            leading = { BookmarkBadge() },
            onGo = {
                showBookmarks = false
                go(it.page, at = it.position.fraction)
            },
            onRemove = { onRemoveBookmark(it.page) },
            onDismiss = { showBookmarks = false },
        )
    }

    if (showToc) {
        TocSheet(
            doc = doc,
            current = chapter,
            onGo = { target, anchor ->
                showToc = false
                go(target, anchor)
            },
            onDismiss = { showToc = false },
        )
    }

    if (showTextSize) {
        TextSizeSheet(textZoom = textZoom, onChange = onTextZoom, onDismiss = { showTextSize = false })
    }
}

/** A chapter's title from the table of contents, else "Chapter N". */
@Composable
private fun chapterTitle(doc: EpubDoc, index: Int): String =
    doc.spine.getOrNull(index)?.title ?: stringResource(R.string.chapter_n, index + 1)

@Composable
private fun ChapterBar(
    title: String,
    chapter: Int,
    count: Int,
    progress: Float,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
) {
    Surface(tonalElevation = 3.dp, shadowElevation = 3.dp) {
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onPrevious, enabled = chapter > 0) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.previous_chapter))
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    stringResource(R.string.chapter_progress, chapter + 1, count, (progress * 100).roundToInt()),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onNext, enabled = chapter < count - 1) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.next_chapter))
            }
        }
    }
}

/** The table of contents, or the chapters in order when the book has none. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TocSheet(doc: EpubDoc, current: Int, onGo: (Int, String?) -> Unit, onDismiss: () -> Unit) {
    val entries = remember(doc) {
        doc.toc.ifEmpty { doc.spine.indices.map { EpubDoc.TocEntry("", it, null, 0) } }
    }
    val start = entries.indexOfLast { it.chapter <= current }.coerceAtLeast(0)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (start - 2).coerceAtLeast(0))
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Text(
            stringResource(R.string.contents),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
        )
        LazyColumn(state = list, contentPadding = PaddingValues(bottom = 16.dp)) {
            itemsIndexed(entries) { i, entry ->
                val here = i == start
                Text(
                    entry.title.ifEmpty { chapterTitle(doc, entry.chapter) },
                    style = if (entry.depth == 0) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                    color = if (here) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) { onGo(entry.chapter, entry.fragment) }
                        .padding(start = (24 + 20 * entry.depth.coerceAtMost(4)).dp, end = 24.dp, top = 12.dp, bottom = 12.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TextSizeSheet(textZoom: Int, onChange: (Int) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(stringResource(R.string.text_size), style = MaterialTheme.typography.titleLarge)
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilledTonalIconButton(onClick = { onChange(textZoom - 10) }) {
                    Icon(Icons.Outlined.TextDecrease, stringResource(R.string.text_smaller))
                }
                Text(
                    "$textZoom%",
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
                FilledTonalIconButton(onClick = { onChange(textZoom + 10) }) {
                    Icon(Icons.Outlined.TextIncrease, stringResource(R.string.text_larger))
                }
            }
            Slider(
                value = textZoom.toFloat(),
                onValueChange = { onChange((it / 10).roundToInt() * 10) },
                valueRange = 70f..220f,
                steps = 14,
            )
        }
    }
}

/** The address chapter [index] is served at, with [anchor] as its fragment. */
private fun chapterUrl(doc: EpubDoc, index: Int, anchor: String?): String {
    val builder = Uri.Builder().scheme("https").authority(HOST).appendPath(BOOK_PATH)
    doc.spine[index].path.split('/').forEach { builder.appendPath(it) }
    if (anchor != null) builder.fragment(anchor)
    return builder.build().toString()
}

/** The reader's own style, added to every chapter: margins, line height, and night colours. */
private fun readerCss(night: Boolean, topPx: Int, bottomPx: Int) = buildString {
    append("html{-webkit-text-size-adjust:100%;scroll-padding-top:${topPx}px;}")
    append("body{max-width:40em;margin:0 auto !important;padding:${topPx}px 22px ${bottomPx}px !important;")
    append("line-height:1.6;overflow-wrap:break-word;}")
    append("img,svg,video{max-width:100% !important;height:auto !important;}")
    append("pre{white-space:pre-wrap;}")
    if (night) {
        append("html,body{background:#222222 !important;color:#D6D6D6 !important;}")
        append("body *{color:inherit !important;background-color:transparent !important;border-color:#555555 !important;}")
        append("a,a *{color:#A8C7FA !important;}")
        append("img{opacity:0.88;}")
    } else {
        append("html,body{background:#FFFFFF !important;}")
    }
}

/**
 * The style added to a chapter for paper: the book's own look at its own text size, on white.
 * The print service sets the margins.
 */
private const val PRINT_CSS = "html{-webkit-text-size-adjust:100%;}" +
    "html,body{background:#FFFFFF !important;}" +
    "body{margin:0 !important;padding:0 !important;line-height:1.6;overflow-wrap:break-word;}" +
    "img,svg,video{max-width:100% !important;height:auto !important;}" +
    "pre{white-space:pre-wrap;}"

/**
 * Hands a chapter to Android's print service, which shows its own dialog (printer, pages,
 * "Save as PDF"). The chapter is laid out again in a web view of its own, never shown, at the
 * normal text size and on white, whatever size and theme the reader is set to. That web view
 * is locked down like the reader's: it can load nothing but the book.
 */
private class ChapterPrinter {
    /** The web view laying out a chapter for the print service; kept until printing ends. */
    private var view: WebView? = null

    fun print(context: Context, doc: EpubDoc, index: Int, title: String) {
        val manager = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return
        val name = title.ifBlank { "EPUB" } // the print framework refuses an empty name
        view?.destroy()
        val web = WebView(context)
        view = web
        val done = {
            if (view === web) view = null
            web.destroy()
        }
        web.settings.apply {
            javaScriptEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            cacheMode = WebSettings.LOAD_NO_CACHE
            textZoom = 100
        }
        web.webViewClient = object : WebViewClient() {
            private var started = false

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                serve(doc, request.url) { PRINT_CSS }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

            override fun onPageFinished(view: WebView, url: String) {
                if (started) return
                started = true
                manager.print(name, ReleasingAdapter(view.createPrintDocumentAdapter(name), done), null)
            }
        }
        web.loadUrl(chapterUrl(doc, index, null))
    }
}

/** Passes everything on to [inner], then calls [onDone] once printing is over. */
private class ReleasingAdapter(
    private val inner: PrintDocumentAdapter,
    private val onDone: () -> Unit,
) : PrintDocumentAdapter() {
    override fun onStart() = inner.onStart()

    override fun onLayout(
        oldAttributes: PrintAttributes?,
        newAttributes: PrintAttributes,
        cancellationSignal: CancellationSignal?,
        callback: LayoutResultCallback,
        extras: Bundle?,
    ) = inner.onLayout(oldAttributes, newAttributes, cancellationSignal, callback, extras)

    override fun onWrite(
        pages: Array<out PageRange>,
        destination: ParcelFileDescriptor,
        cancellationSignal: CancellationSignal?,
        callback: WriteResultCallback,
    ) = inner.onWrite(pages, destination, cancellationSignal, callback)

    override fun onFinish() {
        inner.onFinish()
        onDone()
    }
}

private fun openExternal(context: Context, uri: Uri) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
    } catch (e: ActivityNotFoundException) {
        // Nothing to open it with.
    }
}

/**
 * Loads chapters into the web view and, once one has loaded, scrolls it to where reading was.
 * While that is pending, scroll positions the web view reports are its own, not the reader's.
 */
private class ChapterLoader {
    private var web: BookWebView? = null
    private var target: Float? = null
    var restoring = false
        private set

    /** Told where the chapter really is once a load or a relayout has settled (an anchor's place, say). */
    var onSettled: (Float) -> Unit = {}

    private fun settle() {
        restoring = false
        web?.let { onSettled(it.scrollFraction()) }
    }

    fun attach(view: BookWebView) {
        web = view
    }

    fun detach() {
        web = null
    }

    /** Loads [url]; once loaded, scrolls to [at] of the way down, or (null) leaves it to the URL's anchor. */
    fun load(url: String, at: Float?) {
        val view = web ?: return
        target = at
        restoring = true
        view.loadUrl(url)
    }

    fun onLoaded() {
        val view = web ?: return
        val at = target
        if (at == null) {
            // The URL's anchor: the web view scrolls there itself, give it a moment.
            view.postDelayed(::settle, 250)
            return
        }
        view.scrollWhenReady(at, done = ::settle)
    }

    fun reloadIfShown(at: Float) {
        val view = web ?: return
        if (view.url == null) return
        target = at
        restoring = true
        view.reload()
    }

    fun zoom(percent: Int, at: Float) {
        val view = web ?: return
        if (view.settings.textZoom == percent) return
        restoring = true
        view.settings.textZoom = percent
        view.scrollWhenReady(at, done = ::settle)
    }
}

/** A web view that reports and takes its scroll position as a fraction of the chapter. */
@SuppressLint("ViewConstructor")
private class BookWebView(context: Context) : WebView(context) {
    private val range get() = computeVerticalScrollRange() - height

    fun scrollFraction(): Float = if (range <= 0) 0f else (scrollY.toFloat() / range).coerceIn(0f, 1f)

    /**
     * Scrolls to [fraction] of the way down once the chapter has a height to scroll in (images
     * and fonts can take a moment), then calls [done]. Gives up after about two seconds.
     */
    fun scrollWhenReady(fraction: Float, tries: Int = 40, done: () -> Unit) {
        if (fraction <= 0f) {
            scrollTo(0, 0)
            done()
            return
        }
        if (range > 0) {
            scrollTo(0, (range * fraction).roundToInt())
            // Late layout (images) can still grow the chapter: settle once more, a moment later.
            postDelayed({
                if (range > 0) scrollTo(0, (range * fraction).roundToInt())
                done()
            }, 150)
            return
        }
        if (tries == 0) {
            done()
            return
        }
        postDelayed({ scrollWhenReady(fraction, tries - 1, done) }, 50)
    }

    /**
     * Locks the web view down for book content, which is untrusted: no JavaScript, no access to
     * files or content providers, and nothing from the network (the app has no internet access
     * anyway). Every request is answered from the book's zip or refused.
     */
    @SuppressLint("ClickableViewAccessibility", "SetJavaScriptEnabled")
    fun setup(
        doc: EpubDoc,
        css: () -> String,
        textZoom: Int,
        onTap: () -> Unit,
        onScrolled: (fraction: Float, userScroll: Boolean) -> Unit,
        isRestoring: () -> Boolean,
        onLoaded: () -> Unit,
        onChapterLink: (Int, String?) -> Unit,
        onExternalLink: (Uri) -> Unit,
    ) {
        settings.apply {
            javaScriptEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            cacheMode = WebSettings.LOAD_NO_CACHE
            setSupportZoom(false)
            mediaPlaybackRequiresUserGesture = true
            this.textZoom = textZoom
        }
        isVerticalScrollBarEnabled = true

        var touching = false
        val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                onTap()
                return true
            }
        })
        setOnTouchListener { _, event ->
            taps.onTouchEvent(event)
            touching = event.actionMasked != MotionEvent.ACTION_UP && event.actionMasked != MotionEvent.ACTION_CANCEL
            false // the web view still scrolls and follows links
        }
        setOnScrollChangeListener { _, _, y, _, oldY ->
            if (!isRestoring()) onScrolled(scrollFraction(), touching && abs(y - oldY) > 4)
        }

        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                serve(doc, request.url, css)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (url.host == HOST) {
                    val path = bookPath(url)
                    val target = path?.let(doc::chapterOf) ?: -1
                    if (target >= 0) onChapterLink(target, url.fragment)
                } else if (url.scheme in setOf("http", "https", "mailto")) {
                    onExternalLink(url)
                }
                return true // the web view itself never navigates away from the book
            }

            override fun onPageFinished(view: WebView, url: String) = onLoaded()
        }
    }
}

/** The zip path a book URL points at, or null if it is not one. */
private fun bookPath(url: Uri): String? {
    val segments = url.pathSegments
    if (segments.size < 2 || segments[0] != BOOK_PATH) return null
    return segments.drop(1).joinToString("/")
}

/** Answers a web view request from the book's zip (or with the reader's style); refuses anything else. */
private fun serve(doc: EpubDoc, url: Uri, css: () -> String): WebResourceResponse {
    if (url.scheme != "https" || url.host != HOST) return notFound()
    if (url.path == STYLE_PATH) return response("text/css", css().toByteArray())
    val path = bookPath(url) ?: return notFound()
    val type = mimeType(path)
    val size = doc.size(path)
    if (size < 0) return notFound()

    // Chapters get the reader's style, linked just before </head>.
    if ((type == "application/xhtml+xml" || type == "text/html") && size <= MAX_CHAPTER_BYTES) {
        val bytes = doc.open(path)?.use { it.readBytes() } ?: return notFound()
        return response(type, withStyle(bytes))
    }
    val stream = doc.open(path) ?: return notFound()
    return WebResourceResponse(type, null, 200, "OK", HEADERS, stream)
}

/** [html] with a link to the reader's style before its `</head>`; unchanged if it has none. */
private fun withStyle(html: ByteArray): ByteArray {
    // ISO-8859-1 maps bytes one to one, so the rest of the file comes back byte for byte.
    val text = String(html, Charsets.ISO_8859_1)
    val head = text.indexOf("</head>", ignoreCase = true)
    if (head < 0) return html
    val link = "<link rel=\"stylesheet\" type=\"text/css\" href=\"https://$HOST$STYLE_PATH\"/>"
    return (text.substring(0, head) + link + text.substring(head)).toByteArray(Charsets.ISO_8859_1)
}

/** No caching, and no scripts or plugins even if JavaScript were ever turned on. */
private val HEADERS = mapOf(
    "Cache-Control" to "no-store",
    "Content-Security-Policy" to "script-src 'none'; object-src 'none'",
)

private fun response(type: String, bytes: ByteArray) =
    WebResourceResponse(type, null, 200, "OK", HEADERS, ByteArrayInputStream(bytes))

private fun notFound() =
    WebResourceResponse("text/plain", "utf-8", 404, "Not Found", HEADERS, ByteArrayInputStream(ByteArray(0)))

private fun mimeType(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
    "xhtml", "xht", "xml" -> "application/xhtml+xml"
    "html", "htm" -> "text/html"
    "css" -> "text/css"
    "jpg", "jpeg" -> "image/jpeg"
    "png" -> "image/png"
    "gif" -> "image/gif"
    "svg" -> "image/svg+xml"
    "webp" -> "image/webp"
    "ttf" -> "font/ttf"
    "otf" -> "font/otf"
    "woff" -> "font/woff"
    "woff2" -> "font/woff2"
    "mp3" -> "audio/mpeg"
    "mp4", "m4a" -> "video/mp4"
    else -> "application/octet-stream"
}
