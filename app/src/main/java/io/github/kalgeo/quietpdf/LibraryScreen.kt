// SPDX-License-Identifier: GPL-3.0-only

package io.github.kalgeo.quietpdf

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Covers are drawn at the shape of an A4 page, which most PDFs are close to. */
private const val COVER_ASPECT = 0.707f

/**
 * The home screen: a shelf of the books that have bookmarks, each shown by its cover. Tapping
 * one opens it at the bookmark added last.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    shelf: List<ShelfItem>,
    loading: Boolean,
    error: Int?,
    nightMode: Boolean,
    onToggleNightMode: () -> Unit,
    onErrorShown: () -> Unit,
    onOpenPicker: () -> Unit,
    onOpenBook: (ShelfItem) -> Unit,
    onRemoveBook: (Book) -> Unit,
    isDefault: Boolean,
    showDefaultCard: Boolean,
    onMakeDefault: () -> Unit,
    onDismissDefaultCard: () -> Unit,
) {
    val snackbar = remember { SnackbarHostState() }
    var showAbout by rememberSaveable { mutableStateOf(false) }
    if (showAbout) {
        AboutDialog(
            isDefault = isDefault,
            onMakeDefault = {
                showAbout = false
                onMakeDefault()
            },
            onDismiss = { showAbout = false },
        )
    }
    var removing by remember { mutableStateOf<Book?>(null) }
    val message = error?.let { stringResource(it) }
    LaunchedEffect(message) {
        if (message != null) {
            snackbar.showSnackbar(message)
            onErrorShown()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.library)) },
                actions = {
                    IconButton(onClick = onToggleNightMode) {
                        Icon(
                            if (nightMode) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                            stringResource(if (nightMode) R.string.light_mode else R.string.night_mode),
                        )
                    }
                    IconButton(onClick = { showAbout = true }) {
                        Icon(Icons.Outlined.Info, stringResource(R.string.about))
                    }
                },
            )
        },
        floatingActionButton = {
            if (!loading) {
                ExtendedFloatingActionButton(
                    onClick = onOpenPicker,
                    icon = { Icon(Icons.Outlined.FolderOpen, null) },
                    text = { Text(stringResource(R.string.open_pdf)) },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        when {
            loading -> Box(Modifier.padding(padding).fillMaxSize(), Alignment.Center) {
                CircularProgressIndicator()
            }

            shelf.isEmpty() -> Column(Modifier.padding(padding).fillMaxSize()) {
                if (showDefaultCard) DefaultCard(onMakeDefault, onDismissDefaultCard)
                EmptyLibrary(Modifier.weight(1f))
            }

            else -> {
                val direction = LocalLayoutDirection.current
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 140.dp),
                    contentPadding = PaddingValues(
                        start = padding.calculateStartPadding(direction) + 16.dp,
                        end = padding.calculateEndPadding(direction) + 16.dp,
                        top = padding.calculateTopPadding() + 8.dp,
                        bottom = padding.calculateBottomPadding() + 96.dp, // room for the button
                    ),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    if (showDefaultCard) {
                        item(key = "default", span = { GridItemSpan(maxLineSpan) }) {
                            DefaultCard(onMakeDefault, onDismissDefaultCard, horizontalPadding = 0.dp)
                        }
                    }
                    items(shelf, key = { it.book.fileId }) { item ->
                        BookCard(item, onOpen = { onOpenBook(item) }, onRemove = { removing = item.book })
                    }
                }
            }
        }
    }

    removing?.let { book ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.remove_book_title)) },
            text = { Text(stringResource(R.string.remove_book_text, bookTitle(book.name))) },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    onRemoveBook(book)
                }) { Text(stringResource(R.string.remove_book_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { removing = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

/**
 * Offers to make Quiet PDF the app that opens PDFs. Shown above the library while it is not;
 * the ✕ hides it for good (the same offer stays in About).
 */
@Composable
private fun DefaultCard(
    onMakeDefault: () -> Unit,
    onDismiss: () -> Unit,
    horizontalPadding: Dp = 16.dp,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        modifier = Modifier.fillMaxWidth().padding(horizontal = horizontalPadding, vertical = 8.dp),
    ) {
        Row(Modifier.padding(start = 16.dp, top = 16.dp, bottom = 16.dp, end = 4.dp)) {
            Icon(Icons.Outlined.PictureAsPdf, null, modifier = Modifier.padding(top = 2.dp))
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(stringResource(R.string.default_card_title), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.default_card_text),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Button(onClick = onMakeDefault, modifier = Modifier.padding(top = 12.dp)) {
                    Text(stringResource(R.string.set_default))
                }
            }
            IconButton(onClick = onDismiss) {
                Icon(Icons.Filled.Close, stringResource(R.string.close))
            }
        }
    }
}

@Composable
private fun EmptyLibrary(modifier: Modifier) {
    Column(
        modifier.fillMaxSize().padding(horizontal = 40.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            Icons.Outlined.AutoStories,
            null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(80.dp),
        )
        Text(
            stringResource(R.string.library_empty_title),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 20.dp),
        )
        Text(
            stringResource(R.string.library_empty_text),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 12.dp),
        )
        Row(Modifier.padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.BookmarkAdd, null, tint = MaterialTheme.colorScheme.primary)
            Text(
                stringResource(R.string.library_empty_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

@Composable
private fun BookCard(item: ShelfItem, onOpen: () -> Unit, onRemove: () -> Unit) {
    val book = item.book
    val title = bookTitle(book.name)
    val page = item.latest.page + 1
    val openLabel = stringResource(R.string.open_at_bookmark)
    var menu by remember { mutableStateOf(false) }

    Column(Modifier.clickable(onClickLabel = openLabel, role = Role.Button, onClick = onOpen)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(COVER_ASPECT)
                .shadow(4.dp, RoundedCornerShape(6.dp))
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            val cover = rememberCover(book.fileId)
            if (cover != null) {
                Image(
                    cover,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.TopCenter,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    Icons.Outlined.PictureAsPdf,
                    null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.Center).size(48.dp),
                )
            }
            // The ribbon of the bookmark the book opens at.
            Icon(
                Icons.Filled.Bookmark,
                null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.TopEnd).padding(end = 10.dp).size(28.dp),
            )
        }

        LinearProgressIndicator(
            progress = { page.toFloat() / book.pageCount.coerceAtLeast(1) },
            strokeCap = StrokeCap.Round,
            gapSize = 0.dp,
            drawStopIndicator = {},
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(4.dp),
        )

        Row(Modifier.padding(top = 6.dp)) {
            Column(Modifier.weight(1f).padding(top = 4.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    stringResource(
                        if (book.kind == DocKind.Epub) R.string.chapter_of else R.string.page_of,
                        page,
                        book.pageCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(Icons.Filled.MoreVert, stringResource(R.string.book_options, title))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.remove_book)) },
                        leadingIcon = { Icon(Icons.Outlined.Delete, null) },
                        onClick = {
                            menu = false
                            onRemove()
                        },
                    )
                }
            }
        }
    }
}

/** A book's cover, read from the library's files off the main thread; null until then, or if none. */
@Composable
private fun rememberCover(fileId: String): ImageBitmap? {
    val context = LocalContext.current
    val files = remember(context) { LibraryFiles(context) }
    val cover by produceState<ImageBitmap?>(null, fileId) {
        value = withContext(Dispatchers.IO) { files.loadCover(fileId) }?.asImageBitmap()
    }
    return cover
}

/** A file name as a book title: without its ".pdf" ending. */
fun bookTitle(name: String): String = name.removeSuffix(".pdf").removeSuffix(".PDF").ifBlank { name }
