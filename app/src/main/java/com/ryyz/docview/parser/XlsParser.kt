package com.ryyz.docview.parser

import com.ryyz.docview.core.Limits
import com.ryyz.docview.model.CellAlign
import com.ryyz.docview.model.CellData
import com.ryyz.docview.model.CellStyle
import com.ryyz.docview.model.CellVAlign
import com.ryyz.docview.model.MergedRange
import com.ryyz.docview.model.SheetModel
import com.ryyz.docview.model.WorkbookModel
import org.apache.poi.hssf.record.PaletteRecord
import org.apache.poi.hssf.usermodel.HSSFCellStyle
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.ss.usermodel.BorderStyle
import org.apache.poi.ss.usermodel.Cell
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.ss.usermodel.FillPatternType
import org.apache.poi.ss.usermodel.HorizontalAlignment
import org.apache.poi.ss.usermodel.VerticalAlignment
import org.apache.poi.ss.util.CellRangeAddress
import java.io.File
import java.io.FileInputStream

/**
 * Legacy .xls reader via POI HSSFWorkbook.
 * Uses PaletteRecord byte[] and ExcelFormatUtil instead of HSSFColor / DataFormatter
 * so zero java.awt.Color classes are invoked on Android.
 */
object XlsParser {
    private const val COLOR_AUTOMATIC = 64
    private const val COLOR_FONT_NORMAL = 0x7FFF

    fun parse(file: File): WorkbookModel {
        FileInputStream(file).use { fis ->
            HSSFWorkbook(fis).use { wb ->
                val palette: PaletteRecord = wb.internalWorkbook.customPalette
                val date1904 = wb.internalWorkbook.isUsing1904DateWindowing
                val styles = ArrayList<CellStyle>()
                val styleIndexMap = HashMap<Short, Int>()
                styles.add(CellStyle()) // index 0 default

                fun getStyleIdx(poiStyle: HSSFCellStyle): Int {
                    return styleIndexMap.getOrPut(poiStyle.index) {
                        val font = poiStyle.getFont(wb)
                        val textColor = resolvePaletteColor(palette, font.color.toInt()) ?: 0xFF181C20.toInt()
                        val bg = if (poiStyle.fillPattern == FillPatternType.SOLID_FOREGROUND) {
                            resolvePaletteColor(palette, poiStyle.fillForegroundColor.toInt()) ?: 0
                        } else 0
                        val align = when (poiStyle.alignment) {
                            HorizontalAlignment.CENTER, HorizontalAlignment.CENTER_SELECTION -> CellAlign.CENTER
                            HorizontalAlignment.RIGHT -> CellAlign.RIGHT
                            else -> CellAlign.LEFT
                        }
                        val vAlign = when (poiStyle.verticalAlignment) {
                            VerticalAlignment.TOP -> CellVAlign.TOP
                            VerticalAlignment.BOTTOM -> CellVAlign.BOTTOM
                            else -> CellVAlign.MIDDLE
                        }
                        val cs = CellStyle(
                            bold = font.bold,
                            italic = font.italic,
                            underline = font.underline != 0.toByte(),
                            textColor = textColor,
                            bgColor = bg,
                            fontSizeSp = font.fontHeightInPoints.toFloat().coerceIn(7f, 36f),
                            align = align,
                            vAlign = vAlign,
                            wrapText = poiStyle.wrapText,
                            borderTop = poiStyle.borderTop != BorderStyle.NONE,
                            borderRight = poiStyle.borderRight != BorderStyle.NONE,
                            borderBottom = poiStyle.borderBottom != BorderStyle.NONE,
                            borderLeft = poiStyle.borderLeft != BorderStyle.NONE
                        )
                        styles.add(cs)
                        styles.lastIndex
                    }
                }

                val sheets = ArrayList<SheetModel>()
                for (si in 0 until wb.numberOfSheets) {
                    val sheet = wb.getSheetAt(si)
                    val rowsMap = LinkedHashMap<Int, MutableMap<Int, CellData>>()
                    val colWidths = HashMap<Int, Float>()
                    val rowHeights = HashMap<Int, Float>()
                    var maxRow = 0
                    var maxCol = 0
                    var truncated = false

                    val rowIter = sheet.rowIterator()
                    while (rowIter.hasNext()) {
                        val row = rowIter.next()
                        val rIdx = row.rowNum
                        if (rIdx >= Limits.MAX_SHEET_ROWS) {
                            truncated = true
                            break
                        }
                        if (row.height > 0) {
                            rowHeights[rIdx] = (row.heightInPoints * 1.45f).coerceIn(20f, 360f)
                        }
                        val cellIter = row.cellIterator()
                        while (cellIter.hasNext()) {
                            val cell = cellIter.next()
                            val cIdx = cell.columnIndex
                            if (cIdx >= Limits.MAX_SHEET_COLS) continue
                            val poiStyle = cell.cellStyle as HSSFCellStyle
                            val styleIdx = getStyleIdx(poiStyle)
                            val (display, isNum, formula) = readCellValue(cell, poiStyle, date1904)
                            if (display.isNotEmpty() || formula != null || styleIdx != 0) {
                                val rMap = rowsMap.getOrPut(rIdx) { HashMap() }
                                rMap[cIdx] = CellData(rIdx, cIdx, display, formula, isNum, styleIdx)
                                if (rIdx > maxRow) maxRow = rIdx
                                if (cIdx > maxCol) maxCol = cIdx
                                if (!colWidths.containsKey(cIdx)) {
                                    val wChars = sheet.getColumnWidth(cIdx) / 256f
                                    if (wChars > 0f) colWidths[cIdx] = (wChars * 7.8f + 12f).coerceIn(24f, 480f)
                                }
                            }
                        }
                    }

                    val merges = ArrayList<MergedRange>()
                    for (mi in 0 until sheet.numMergedRegions) {
                        val mr: CellRangeAddress = sheet.getMergedRegion(mi)
                        merges.add(MergedRange(mr.firstRow, mr.firstColumn, mr.lastRow, mr.lastColumn))
                        if (mr.lastRow > maxRow) maxRow = mr.lastRow.coerceAtMost(Limits.MAX_SHEET_ROWS - 1)
                        if (mr.lastColumn > maxCol) maxCol = mr.lastColumn.coerceAtMost(Limits.MAX_SHEET_COLS - 1)
                    }

                    sheets.add(
                        SheetModel(
                            name = sheet.sheetName ?: "Sheet${si + 1}",
                            rowCount = (maxRow + 1).coerceAtLeast(1),
                            colCount = (maxCol + 1).coerceAtLeast(1),
                            rows = rowsMap,
                            mergedRanges = merges,
                            colWidthsPx = colWidths,
                            rowHeightsPx = rowHeights,
                            truncated = truncated
                        )
                    )
                }
                return WorkbookModel(
                    sheets.ifEmpty { listOf(SheetModel("Sheet1", 1, 1, emptyMap())) },
                    styles
                )
            }
        }
    }

    private fun readCellValue(cell: Cell, style: HSSFCellStyle, date1904: Boolean): Triple<String, Boolean, String?> {
        return when (cell.cellType) {
            CellType.STRING -> Triple(cell.stringCellValue.orEmpty(), false, null)
            CellType.NUMERIC -> {
                val formatted = ExcelFormatUtil.formatNumeric(
                    raw = cell.numericCellValue.toString(),
                    numFmtId = style.dataFormat.toInt(),
                    customFormat = style.dataFormatString,
                    date1904 = date1904
                )
                Triple(formatted, true, null)
            }
            CellType.BOOLEAN -> Triple(if (cell.booleanCellValue) "TRUE" else "FALSE", false, null)
            CellType.FORMULA -> {
                val f = runCatching { cell.cellFormula }.getOrNull()
                when (cell.cachedFormulaResultType) {
                    CellType.NUMERIC -> Triple(
                        ExcelFormatUtil.formatNumeric(
                            raw = cell.numericCellValue.toString(),
                            numFmtId = style.dataFormat.toInt(),
                            customFormat = style.dataFormatString,
                            date1904 = date1904
                        ),
                        true, f
                    )
                    CellType.STRING -> Triple(cell.stringCellValue.orEmpty(), false, f)
                    CellType.BOOLEAN -> Triple(if (cell.booleanCellValue) "TRUE" else "FALSE", false, f)
                    else -> Triple("", false, f)
                }
            }
            CellType.ERROR -> Triple("#ERR", false, null)
            else -> Triple("", false, null)
        }
    }

    private fun resolvePaletteColor(palette: PaletteRecord, index: Int): Int? {
        if (index == COLOR_AUTOMATIC || index == COLOR_FONT_NORMAL || index < 0) return null
        val rgb = palette.getColor(index) ?: return null
        if (rgb.size < 3) return null
        val r = rgb[0].toInt() and 0xFF
        val g = rgb[1].toInt() and 0xFF
        val b = rgb[2].toInt() and 0xFF
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
