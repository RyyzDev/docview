# DocView

Lightweight, offline, ad-free native Android 10+ (API 29) viewer for `.doc`, `.docx`, `.xls`, `.xlsx`, `.ppt`, and `.pptx` files.

Built as a system-style helper app: no home screen, no history storage, no `INTERNET` or storage permissions.

## Stack

- Kotlin + Android Views (`minSdk = 29`, `targetSdk = 35`)
- Custom streaming OOXML parsers (`ZipFile` + `XmlPullParser`) for `.docx`, `.xlsx`, `.pptx`
- Apache POI `poi` + `poi-scratchpad` (`5.4.1`, no `poi-ooxml`) for `.doc`, `.xls`, and pure record-level `.ppt` parsing (zero `java.awt` calls)
- Offline sandboxed `WebView` (`javaScriptEnabled = false`) for authentic page-size Word layout
- Custom virtualized 2D `Canvas` grid for spreadsheets
- Custom `Canvas` slide viewer with horizontal swipe, pinch-zoom, and landscape fullscreen
- Password prompt + decryption for encrypted OOXML (Agile & Standard) and legacy `.xls` files

## Build

Requires Android SDK and JDK 17/21.

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleRelease
```

For signed release builds, create `app/signing.properties` (gitignored) or set `DOCVIEW_KEYSTORE`, `DOCVIEW_STORE_PASSWORD`, `DOCVIEW_KEY_ALIAS`, and `DOCVIEW_KEY_PASSWORD`.
