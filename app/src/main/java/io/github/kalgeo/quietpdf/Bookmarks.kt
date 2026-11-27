// SPDX-License-Identifier: GPL-3.0-only

package io.github.kalgeo.quietpdf

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.BookmarkRemove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/**
 * The document's bookmarks: add or remove one on [currentPage], jump to one, remove one.
 * At most one bookmark per page; [bookmarks] is in page order.
 */
@Composable
fun BookmarksDialog(
    bookmarks: List<Position>,
    currentPage: Int,
    onAdd: () -> Unit,
    onRemove: (page: Int) -> Unit,
    onGo: (Position) -> Unit,
    onDismiss: () -> Unit,
) {
    val marked = bookmarks.any { it.page == currentPage }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.bookmarks)) },
        text = {
            Column {
                if (marked) {
                    TextButton(onClick = { onRemove(currentPage) }) {
                        Icon(Icons.Outlined.BookmarkRemove, null, Modifier.padding(end = 8.dp))
                        Text(stringResource(R.string.bookmark_remove_page, currentPage + 1))
                    }
                } else {
                    TextButton(onClick = onAdd) {
                        Icon(Icons.Outlined.BookmarkAdd, null, Modifier.padding(end = 8.dp))
                        Text(stringResource(R.string.bookmark_add_page, currentPage + 1))
                    }
                }

                if (bookmarks.isEmpty()) {
                    Text(
                        stringResource(R.string.bookmarks_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                } else {
                    LazyColumn(Modifier.padding(top = 8.dp).heightIn(max = 320.dp)) {
                        items(bookmarks, key = { it.page }) { bookmark ->
                            ListItem(
                                headlineContent = { Text(stringResource(R.string.bookmark_page, bookmark.page + 1)) },
                                leadingContent = {
                                    Icon(Icons.Filled.Bookmark, null, tint = MaterialTheme.colorScheme.primary)
                                },
                                trailingContent = {
                                    IconButton(onClick = { onRemove(bookmark.page) }) {
                                        Icon(Icons.Filled.Close, stringResource(R.string.bookmark_remove))
                                    }
                                },
                                // The dialog has its own surface colour; a list item's would show as a band.
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                modifier = Modifier.clickable { onGo(bookmark) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
        },
    )
}
