package com.ryyz.docview.model

data class WordDocument(
    val pageWidthPt: Float = 595.28f,   // A4 width
    val pageHeightPt: Float = 841.89f,  // A4 height
    val marginTopPt: Float = 56.7f,
    val marginBottomPt: Float = 56.7f,
    val marginLeftPt: Float = 56.7f,
    val marginRightPt: Float = 56.7f,
    val htmlFileName: String = "document.html",
    val plainTextPreview: String = ""
)
