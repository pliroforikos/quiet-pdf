// SPDX-License-Identifier: GPL-3.0-only

package io.github.kalgeo.quietpdf

import android.text.format.DateUtils
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

private val ThumbWidth = 52.dp

/**
 * The document's bookmarks, in a sheet from the bottom: each with [leading] (a picture of its
 * page, in a PDF), its [title], when it was added, and whether the reader is on that page (or
 * chapter) now. Tapping one goes there.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookmarksSheet(
    bookmarks: List<Bookmark>,
    currentPage: Int,
    title: @Composable (Bookmark) -> String,
    leading: @Composable (Bookmark) -> Unit,
    onGo: (Bookmark) -> Unit,
    onRemove: (Bookmark) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Text(
            stringResource(R.string.bookmarks),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
        )

        if (bookmarks.isEmpty()) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    Icons.Outlined.BookmarkBorder,
                    null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(48.dp),
                )
                Text(
                    stringResource(R.string.bookmarks_empty_title),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                )
                Text(
                    stringResource(R.string.bookmarks_empty_text),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                items(bookmarks, key = { it.page }) { bookmark ->
                    BookmarkRow(
                        bookmark = bookmark,
                        title = title(bookmark),
                        leading = { leading(bookmark) },
                        here = bookmark.page == currentPage,
                        onGo = { onGo(bookmark) },
                        onRemove = { onRemove(bookmark) },
                    )
                }
            }
        }
    }
}

@Composable
private fun BookmarkRow(
    bookmark: Bookmark,
    title: String,
    leading: @Composable () -> Unit,
    here: Boolean,
    onGo: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = stringResource(R.string.go_to_bookmark), role = Role.Button, onClick = onGo)
            .padding(start = 24.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()

        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2)
            if (bookmark.time > 0) {
                Text(
                    DateUtils.getRelativeTimeSpanString(
                        bookmark.time,
                        System.currentTimeMillis(),
                        DateUtils.MINUTE_IN_MILLIS,
                    ).toString(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (here) {
                Text(
                    stringResource(R.string.bookmark_here),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }

        IconButton(onClick = onRemove) {
            Icon(Icons.Outlined.Delete, stringResource(R.string.bookmark_remove_named, title))
        }
    }
}

/** A small picture of page [index], as the reader shows it (inverted in night mode). */
@Composable
fun PageThumbnail(doc: PdfDoc, index: Int, nightMode: Boolean) {
    val widthPx = with(LocalDensity.current) { ThumbWidth.roundToPx() }
    val image by produceState<ImageBitmap?>(null, doc, index, widthPx) {
        value = doc.render(index, widthPx)?.asImageBitmap()
    }
    val size = doc.pageSize(index)
    Box(
        Modifier
            .size(ThumbWidth, ThumbWidth * (size.height.toFloat() / size.width).coerceIn(0.5f, 2f))
            .clip(RoundedCornerShape(4.dp))
            .background(if (nightMode) NightPage else Color.White)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(4.dp))
    ) {
        image?.let {
            Image(
                it,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                colorFilter = if (nightMode) NightFilter else null,
                modifier = Modifier.matchParentSize(),
            )
        }
    }
}

/** In place of a page picture, where there is none (an EPUB chapter): a bookmark on a tinted card. */
@Composable
fun BookmarkBadge() {
    Box(
        Modifier
            .size(ThumbWidth, ThumbWidth)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Filled.Bookmark, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}
