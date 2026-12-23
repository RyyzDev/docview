package com.ryyz.docview.model

enum class CellAlign { LEFT, CENTER, RIGHT }
enum class CellVAlign { TOP, MIDDLE, BOTTOM }

data class CellStyle(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val textColor: Int = 0xFF181C20.toInt(),
    val bgColor: Int = 0, // 0 = transparent (default)
    val fontSizeSp: Float = 12f,
    val align: CellAlign = CellAlign.LEFT,
    val vAlign: CellVAlign = CellVAlign.MIDDLE,
    val wrapText: Boolean = false,
    val borderTop: Boolean = false,
    val borderRight: Boolean = false,
    val borderBottom: Boolean = false,
    val borderLeft: Boolean = false
)

data class CellData(
    val row: Int,
    val col: Int,
    val displayText: String,
    val formula: String? = null,
    val isNumeric: Boolean = false,
    val styleIndex: Int = 0
)

data class MergedRange(
    val firstRow: Int,
    val firstCol: Int,
    val lastRow: Int,
    val lastCol: Int
)

data class SheetModel(
    val name: String,
    val rowCount: Int,
    val colCount: Int,
    // Sparse row -> (col -> CellData) to keep memory tiny on Oppo A15s
    val rows: Map<Int, Map<Int, CellData>>,
    val mergedRanges: List<MergedRange> = emptyList(),
    val colWidthsPx: Map<Int, Float> = emptyMap(),
    val rowHeightsPx: Map<Int, Float> = emptyMap(),
    val truncated: Boolean = false
)

data class WorkbookModel(
    val sheets: List<SheetModel>,
    val styles: List<CellStyle> = listOf(CellStyle())
) {
    fun styleAt(index: Int): CellStyle = styles.getOrElse(index) { CellStyle() }
}
