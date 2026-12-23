package com.ryyz.docview.model

enum class SlideAlign { LEFT, CENTER, RIGHT }
enum class SlideVAlign { TOP, MIDDLE, BOTTOM }
enum class SlideShapeKind { RECT, ROUND_RECT, ELLIPSE, LINE, ARROW_LINE, OTHER }

data class SlideRun(
    val text: String,
    val fontSizePt: Float = 18f,
    val color: Int = 0xFF181C20.toInt(),
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false
)

data class SlideParagraph(
    val runs: List<SlideRun>,
    val align: SlideAlign = SlideAlign.LEFT,
    val bullet: String? = null
)

sealed class SlideElement {
    abstract val x: Float
    abstract val y: Float
    abstract val w: Float
    abstract val h: Float

    data class Shape(
        override val x: Float,
        override val y: Float,
        override val w: Float,
        override val h: Float,
        val kind: SlideShapeKind = SlideShapeKind.RECT,
        val fillColor: Int = 0,          // 0 = none
        val gradientEndColor: Int = 0,   // 0 = solid fill
        val strokeColor: Int = 0,        // 0 = none
        val strokeWidthPt: Float = 1f,
        val paragraphs: List<SlideParagraph> = emptyList(),
        val vAlign: SlideVAlign = SlideVAlign.TOP,
        val rotationDeg: Float = 0f
    ) : SlideElement()

    data class Image(
        override val x: Float,
        override val y: Float,
        override val w: Float,
        override val h: Float,
        val mediaFileName: String
    ) : SlideElement()

    data class Table(
        override val x: Float,
        override val y: Float,
        override val w: Float,
        override val h: Float,
        val colWidths: List<Float>,
        val rowHeights: List<Float>,
        val cells: List<List<SlideTableCell>>
    ) : SlideElement()
}

data class SlideTableCell(
    val paragraphs: List<SlideParagraph>,
    val fillColor: Int = 0,
    val borderColor: Int = 0xFF9AA5B1.toInt(),
    val rowSpan: Int = 1,
    val colSpan: Int = 1,
    val covered: Boolean = false
)

data class SlideModel(
    val index: Int,
    val bgColor: Int = 0xFFFFFFFF.toInt(),
    val bgGradientEndColor: Int = 0,
    val bgImageFileName: String? = null,
    val elements: List<SlideElement>,
    val title: String = ""
) {
    fun extractPlainText(): String {
        val sb = StringBuilder()
        elements.forEach { el ->
            when (el) {
                is SlideElement.Shape -> el.paragraphs.forEach { p ->
                    val line = p.runs.joinToString("") { it.text }.trim()
                    if (line.isNotEmpty()) sb.appendLine(line)
                }
                is SlideElement.Table -> el.cells.forEach { row ->
                    val rowText = row.filter { !it.covered }.joinToString(" | ") { cell ->
                        cell.paragraphs.joinToString(" ") { p -> p.runs.joinToString("") { it.text } }.trim()
                    }.trim()
                    if (rowText.isNotEmpty()) sb.appendLine(rowText)
                }
                is SlideElement.Image -> Unit
            }
        }
        return sb.toString().trim()
    }
}

data class PresentationModel(
    val widthPt: Float = 720f,   // 10 in (standard 4:3 default; 960x540 for 16:9)
    val heightPt: Float = 405f,
    val slides: List<SlideModel>,
    val truncated: Boolean = false
)
