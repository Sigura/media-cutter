package com.mediacutter.domain.model

enum class MediaType { FOLDER, IMAGE, ANIMATED, VIDEO, PARTIAL, OTHER }

/** Sub-kind for [MediaType.OTHER], picks the tile icon (README §3). */
enum class OtherKind {
    TEXT,
    /** Source code: monospace text preview (README §3.10). */
    CODE,
    /** Word processor documents (doc, docx, odt, rtf). */
    DOCUMENT,
    PDF,
    /** E-books and comics (EPUB, FB2, CBZ…): the cover on the tile (todo §1.0). */
    BOOK,
    /** SVG drawings: drawn on the tile (todo §10.10), opened with other apps. */
    VECTOR,
    AUDIO,
    ARCHIVE,
    APK,
    UNKNOWN,
    ;

    /** Tiles show the first lines of the file (README §3.10). */
    val hasTextPreview: Boolean get() = this == TEXT || this == CODE
}
