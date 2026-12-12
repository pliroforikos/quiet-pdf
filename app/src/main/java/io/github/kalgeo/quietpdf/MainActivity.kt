// SPDX-License-Identifier: GPL-3.0-only

package io.github.kalgeo.quietpdf

import android.content.ContentResolver
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

class MainActivity : ComponentActivity() {
    private val vm: ReaderViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (DefaultApp.isSample(this, intent)) {
            // Quiet PDF was picked in the "Open with" dialog that "Set as default" brought up:
            // say whether it is the default now, instead of showing the page used to ask.
            DefaultApp.confirmChoice(this)
            finish()
            return
        }
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            AppTheme { App(vm, onExit = ::finish) }
        }
    }

    override fun onResume() {
        super.onResume()
        vm.refresh() // another window of the app may have saved something meanwhile
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        // The one-page PDF the app made itself, to bring up "Open with" when setting the default.
        if (DefaultApp.isSample(this, intent)) {
            DefaultApp.confirmChoice(this)
            return
        }
        val uri = intent.data ?: return
        // Only content URIs, as the intent filter says. An explicit intent skips the filter, and
        // a file:// URI would be opened with this app's own rights, its private files included.
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return
        vm.open(uri, external = true)
    }
}

@Composable
private fun App(vm: ReaderViewModel, onExit: () -> Unit) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.open(uri)
    }

    // Whether Quiet PDF opens PDFs from other apps, checked again whenever the app comes back
    // (the user may have changed it in the settings, or in the "Open with" dialog).
    val context = LocalContext.current
    var pdfDefault by remember { mutableStateOf(DefaultApp.current(context)) }
    // Sent to another app's settings to clear its defaults: on return, ask for the choice.
    var clearing by rememberSaveable { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        pdfDefault = DefaultApp.current(context)
        if (clearing) {
            clearing = false
            if (pdfDefault == PdfDefault.None) DefaultApp.askToChoose(context)
        }
    }
    val makeDefault: () -> Unit = {
        when (val now = DefaultApp.current(context)) {
            is PdfDefault.Other -> { clearing = DefaultApp.openDefaultsSettings(context, now.packageName) }
            PdfDefault.None -> DefaultApp.askToChoose(context)
            PdfDefault.Us -> { pdfDefault = now }
        }
    }

    when (val screen = vm.screen) {
        is Screen.Reader -> key(screen) {
            NightTheme(enabled = vm.nightMode) {
                ReaderScreen(
                    reader = screen,
                    nightMode = vm.nightMode,
                    onToggleNightMode = vm::toggleNightMode,
                    onBack = { if (screen.external) onExit() else vm.closeDocument() },
                    onPositionChanged = { vm.savePosition(screen, it) },
                    bookmarks = vm.bookmarks,
                    onAddBookmark = { vm.addBookmark(screen, it) },
                    onRemoveBookmark = { vm.removeBookmark(screen, it) },
                    onRestoreBookmark = { vm.restoreBookmark(screen, it) },
                )
            }
        }

        is Screen.EpubReader -> key(screen) {
            NightTheme(enabled = vm.nightMode) {
                EpubReaderScreen(
                    reader = screen,
                    nightMode = vm.nightMode,
                    onToggleNightMode = vm::toggleNightMode,
                    textZoom = vm.textZoom,
                    onTextZoom = vm::changeTextZoom,
                    onBack = { if (screen.external) onExit() else vm.closeDocument() },
                    onPositionChanged = { vm.savePosition(screen, it) },
                    bookmarks = vm.bookmarks,
                    onAddBookmark = { vm.addBookmark(screen, it) },
                    onRemoveBookmark = { vm.removeBookmark(screen, it) },
                    onRestoreBookmark = { vm.restoreBookmark(screen, it) },
                )
            }
        }

        else -> NightTheme(enabled = vm.nightMode) {
            LibraryScreen(
                shelf = vm.shelf,
                loading = screen is Screen.Loading,
                error = vm.error,
                nightMode = vm.nightMode,
                onToggleNightMode = vm::toggleNightMode,
                onErrorShown = vm::clearError,
                onOpenPicker = { picker.launch(arrayOf("application/pdf", "application/epub+zip")) },
                onOpenBook = vm::openBook,
                onRemoveBook = vm::removeFromLibrary,
                isDefault = pdfDefault == PdfDefault.Us,
                showDefaultCard = pdfDefault != PdfDefault.Us && !vm.defaultCardDismissed,
                onMakeDefault = makeDefault,
                onDismissDefaultCard = vm::dismissDefaultCard,
            )
            if (screen is Screen.Password) key(screen) {
                PasswordDialog(
                    name = screen.name,
                    wrong = screen.wrong,
                    onOpen = { vm.open(screen.uri, screen.external, name = screen.name, startAt = screen.startAt, password = it) },
                    onCancel = { if (screen.external) onExit() else vm.cancelPassword() },
                )
            }
        }
    }
}

@Composable
private fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = colors, content = content)
}
