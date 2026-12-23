package com.ryyz.docview.core

object Limits {
    const val MAX_INPUT_FILE_BYTES = 80L * 1024 * 1024
    const val MAX_ZIP_TOTAL_BYTES = 128L * 1024 * 1024
    const val MAX_ZIP_ENTRY_BYTES = 32L * 1024 * 1024
    const val MAX_ZIP_ENTRIES = 4_000
    const val MAX_ZIP_RATIO = 200L
    const val MAX_XML_DEPTH = 64
    const val MAX_IMAGE_DIM_PX = 1600
    const val MAX_IMAGE_BYTES = 12 * 1024 * 1024
    const val MAX_SHEET_ROWS = 50_000
    const val MAX_SHEET_COLS = 512
    const val MAX_SLIDES = 500
    const val MAX_TEXT_CHARS_PER_DOC = 8_000_000
}
