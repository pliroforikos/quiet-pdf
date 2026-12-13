# Quiet PDF Reader

A small PDF and EPUB reader for Android, with a library of the books you are reading.

No ads, no tracking, no accounts. The app has no internet permission, so it cannot send
anything anywhere.

<p align="center">
  <img src="docs/screenshots/framed/2-reader.png" width="19%" alt="A PDF open, with the title bar showing">
  <img src="docs/screenshots/framed/3-fullscreen.png" width="19%" alt="Reading in full screen, with no bars">
  <img src="docs/screenshots/framed/4-search.png" width="19%" alt="Search results highlighted on the page">
  <img src="docs/screenshots/framed/5-night.png" width="19%" alt="Night mode">
  <img src="docs/screenshots/framed/1-recent.png" width="19%" alt="The list of recent files">
</p>

## Download

Get the APK from the [latest release](https://github.com/KalGeo/quiet-pdf/releases/latest)
and open it on your phone. The first time, Android asks you to allow your browser or file
manager to install apps.

## Features

**Library and bookmarks**

- A library on the home screen: the covers of the books you have bookmarked, each with its
  progress, opening at the bookmark you added last
- One tap bookmarks the page you are reading, or takes the bookmark off, with Undo
- The bookmarks of a book in a list, each with a picture of its page and when you added it
- Remembers exactly where you stopped in each file, however you open it next time

**PDF**

- Continuous vertical scrolling with pinch and double-tap zoom; pages are re-rendered sharper when you zoom in
- Scrolling stays on one axis (up-down or sideways), so a zoomed-in column stays centred
- Text search with highlighted results (Android 15, or 12–14 with a recent Google Play system update)
- Select and copy text: long-press a word, drag the handles (same as search)
- Password-protected PDFs (same as search); the password is never stored
- Letters of fonts a PDF names but does not include (Greek, for example) still show
- Offers to become the default app for PDFs
- Printing, through Android's own print dialog (printers or Save as PDF)
- Sharing, through Android's share sheet (Viber, Gmail, Bluetooth…), under the file's own name
- Go to page, by number or with a slider

**EPUB** (EPUB 2 and 3)

- Chapter by chapter reading, scrolling down, with previous and next chapter
- Table of contents, links between chapters, the book's own cover in the library
- Text size from 70% to 220%
- Sharing the book, and printing the chapter you are reading at the normal text size (printers or Save as PDF)

**Everywhere**

- Full-screen reading: the bars hide as soon as you scroll and come back with a tap
- Night mode with soft dark grey pages, for the library too
- Shows up in "Open with" for PDFs and EPUBs in other apps
- English and Greek interface

Not supported: EPUBs with copy protection (DRM), search in EPUBs, annotations, form filling.

## Requirements

Android 8.0 (API 26) or newer. Text search, selecting text and password-protected PDFs use
what the platform PDF renderer offers: from Android 15 (API 35), and on Android 12 to 14
once Google Play system updates have brought the PDF module to S extensions 13
(`PdfRendererPreV`). Without it the search button is hidden, a protected PDF says what it
needs, and everything else works.

EPUBs are shown in Android's WebView with JavaScript turned off and no access to files or
the network: a book's pages can only load what is inside the book.

## Privacy

Quiet PDF Reader collects nothing. See [PRIVACY.md](PRIVACY.md).

## Building

You need a full JDK 17 or newer and the Android SDK (platform 36).

```sh
./gradlew assembleRelease
```

The APK is written to `app/build/outputs/apk/release/`. Official releases are signed with a
key described by a `keystore.properties` file that is not in the repository; without that
file the release APK is unsigned. To try the app on your own device, build and install a
debug version instead:

```sh
./gradlew installDebug
```

## Ελληνικά

Το Quiet PDF Reader είναι ένας μικρός αναγνώστης PDF και EPUB για Android: χωρίς
διαφημίσεις, χωρίς παρακολούθηση, χωρίς λογαριασμούς και χωρίς πρόσβαση στο internet. Τα
βιβλία στα οποία βάζεις σελιδοδείκτη εμφανίζονται ως εξώφυλλα στη βιβλιοθήκη της αρχικής
οθόνης και ανοίγουν στον τελευταίο σελιδοδείκτη. Τα μενού της εφαρμογής είναι και στα
ελληνικά. Κατέβασε το APK από την
[τελευταία έκδοση](https://github.com/KalGeo/quiet-pdf/releases/latest).

## License

Copyright (C) 2026 Georgios Kakavelakis

This program is free software: you can redistribute it and/or modify it under the terms of
the GNU General Public License version 3 as published by the Free Software Foundation.

This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
See [LICENSE](LICENSE) for the full text.

The fonts in `app/src/main/assets/fonts`, added to PDFs that name fonts they do not include,
are subsets of the [Liberation fonts](https://github.com/liberationfonts/liberation-fonts),
under the SIL Open Font License 1.1 (see [OFL.txt](app/src/main/assets/fonts/OFL.txt)).
`tools/make_fonts.py` makes them.
