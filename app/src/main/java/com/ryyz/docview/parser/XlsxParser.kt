package com.ryyz.docview.parser

import com.ryyz.docview.core.Limits
import com.ryyz.docview.model.CellAlign
import com.ryyz.docview.model.CellData
import com.ryyz.docview.model.CellStyle
import com.ryyz.docview.model.CellVAlign
import com.ryyz.docview.model.MergedRange
import com.ryyz.docview.model.SheetModel
import com.ryyz.docview.model.WorkbookModel
import org.xmlpull.v1.XmlPullParser
import java.io.File

object XlsxParser {
    private data class FontDef(
        val bold: Boolean = false,
        val italic: Boolean = false,
        val underline: Boolean = false,
        val sizeSp: Float = 12f,
        val color: Int = 0xFF181C20.toInt()
    )

    private data class StyleBundle(
        val cellStyles: List<CellStyle>,
        val numFmtIds: List<Int>,
        val customFmts: Map<Int, String>
    )

    private data class SheetMeta(val name: String, val path: String)

    fun parse(file: File): WorkbookModel {
        OoxmlZip(file).use { zip ->
            val theme = parseThemeColors(zip, "xl/theme/theme1.xml")
            val sharedStrings = parseSharedStrings(zip)
            val styleBundle = parseStyles(zip, theme)
            val (sheetMetas, date1904) = parseWorkbook(zip)
            val sheets = sheetMetas.mapNotNull { meta ->
                runCatching { parseSheet(zip, meta, sharedStrings, styleBundle, date1904) }.getOrNull()
            }
            if (sheets.isEmpty()) {
                return WorkbookModel(
                    listOf(SheetModel("Sheet1", 1, 1, emptyMap())),
                    styleBundle.cellStyles
                )
            }
            return WorkbookModel(sheets, styleBundle.cellStyles)
        }
    }

    private fun parseWorkbook(zip: OoxmlZip): Pair<List<SheetMeta>, Boolean> {
        val rels = zip.readRels("xl/_rels/workbook.xml.rels")
        val p = zip.parseXml("xl/workbook.xml") ?: return Pair(emptyList(), false)
        val sheets = ArrayList<SheetMeta>()
        var date1904 = false
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.START_TAG) {
                when (p.localTag()) {
                    "workbookPr" -> {
                        val d = p.attr("date1904")
                        date1904 = d == "1" || d.equals("true", ignoreCase = true)
                    }
                    "sheet" -> {
                        val name = p.attr("name") ?: "Sheet${sheets.size + 1}"
                        val rId = p.rId()
                        val target = if (rId != null) rels[rId]?.target else null
                        if (target != null && zip.hasEntry(target)) {
                            sheets.add(SheetMeta(name, target))
                        }
                    }
                }
            }
        }
        return Pair(sheets, date1904)
    }

    private fun parseSharedStrings(zip: OoxmlZip): List<String> {
        val p = zip.parseXml("xl/sharedStrings.xml") ?: return emptyList()
        val list = ArrayList<String>()
        var inSi = false
        var inT = false
        var inRPh = false
        val sb = StringBuilder()
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> when (p.localTag()) {
                    "si" -> { inSi = true; sb.setLength(0) }
                    "rPh" -> if (inSi) inRPh = true
                    "t" -> if (inSi && !inRPh) inT = true
                }
                XmlPullParser.TEXT -> if (inSi && inT && !inRPh) sb.append(p.text.orEmpty())
                XmlPullParser.END_TAG -> when (p.localTag()) {
                    "t" -> inT = false
                    "rPh" -> inRPh = false
                    "si" -> { inSi = false; list.add(sb.toString()) }
                }
            }
        }
        return list
    }

    private fun parseStyles(zip: OoxmlZip, theme: Map<String, Int>): StyleBundle {
        val defaultStyle = CellStyle()
        val p = zip.parseXml("xl/styles.xml")
            ?: return StyleBundle(listOf(defaultStyle), listOf(0), emptyMap())

        val customFmts = HashMap<Int, String>()
        val fonts = ArrayList<FontDef>()
        val fills = ArrayList<Int>()
        val borders = ArrayList<BooleanArray>() // top, right, bottom, left
        val cellStyles = ArrayList<CellStyle>()
        val numFmtIds = ArrayList<Int>()

        var section = ""
        var curFont: FontDef? = null
        var curFillBg = 0
        var curPattern = ""
        var curBorder: BooleanArray? = null
        var curSide = ""
        var curNumFmtId = 0
        var curFontId = 0
        var curFillId = 0
        var curBorderId = 0
        var curAlign = CellAlign.LEFT
        var curVAlign = CellVAlign.MIDDLE
        var curWrap = false
        var inXf = false

        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> {
                    val tag = p.localTag()
                    when (tag) {
                        "numFmt" -> {
                            val id = p.attr("numFmtId")?.toIntOrNull()
                            val code = p.attr("formatCode")
                            if (id != null && code != null) customFmts[id] = code
                        }
                        "fonts", "fills", "borders", "cellXfs", "cellStyleXfs" -> section = tag
                        "font" -> if (section == "fonts") curFont = FontDef()
                        "b" -> if (curFont != null) curFont = curFont.copy(bold = p.attr("val") != "0")
                        "i" -> if (curFont != null) curFont = curFont.copy(italic = p.attr("val") != "0")
                        "u" -> if (curFont != null) curFont = curFont.copy(underline = p.attr("val") != "none")
                        "sz" -> if (curFont != null) p.attr("val")?.toFloatOrNull()?.let { curFont = curFont!!.copy(sizeSp = it.coerceIn(7f, 36f)) }
                        "color" -> if (curFont != null) resolveXlsxColor(p, theme)?.let { curFont = curFont!!.copy(color = it) }
                        "fill" -> if (section == "fills") { curFillBg = 0; curPattern = "" }
                        "patternFill" -> if (section == "fills") curPattern = p.attr("patternType").orEmpty()
                        "fgColor" -> if (section == "fills" && curPattern == "solid") {
                            resolveXlsxColor(p, theme)?.let { curFillBg = it }
                        }
                        "border" -> if (section == "borders") curBorder = BooleanArray(4)
                        "top", "right", "bottom", "left" -> if (curBorder != null) {
                            curSide = tag
                            val st = p.attr("style")
                            if (!st.isNullOrEmpty() && st != "none") {
                                markBorder(curBorder, tag)
                            }
                        }
                        "xf" -> if (section == "cellXfs") {
                            inXf = true
                            curNumFmtId = p.attr("numFmtId")?.toIntOrNull() ?: 0
                            curFontId = p.attr("fontId")?.toIntOrNull() ?: 0
                            curFillId = p.attr("fillId")?.toIntOrNull() ?: 0
                            curBorderId = p.attr("borderId")?.toIntOrNull() ?: 0
                            curAlign = CellAlign.LEFT
                            curVAlign = CellVAlign.MIDDLE
                            curWrap = false
                        }
                        "alignment" -> if (inXf) {
                            curAlign = when (p.attr("horizontal")?.lowercase()) {
                                "center", "centercontinuous" -> CellAlign.CENTER
                                "right" -> CellAlign.RIGHT
                                else -> CellAlign.LEFT
                            }
                            curVAlign = when (p.attr("vertical")?.lowercase()) {
                                "top" -> CellVAlign.TOP
                                "bottom" -> CellVAlign.BOTTOM
                                else -> CellVAlign.MIDDLE
                            }
                            curWrap = p.attr("wrapText") == "1" || p.attr("wrapText").equals("true", ignoreCase = true)
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val tag = p.localTag()
                    when (tag) {
                        "font" -> curFont?.let { fonts.add(it); curFont = null }
                        "fill" -> if (section == "fills") fills.add(if (curPattern == "solid") curFillBg else 0)
                        "border" -> curBorder?.let { borders.add(it); curBorder = null }
                        "top", "right", "bottom", "left" -> curSide = ""
                        "xf" -> if (inXf) {
                            inXf = false
                            val f = fonts.getOrElse(curFontId) { FontDef() }
                            val bg = fills.getOrElse(curFillId) { 0 }
                            val b = borders.getOrElse(curBorderId) { BooleanArray(4) }
                            cellStyles.add(
                                CellStyle(
                                    bold = f.bold,
                                    italic = f.italic,
                                    underline = f.underline,
                                    textColor = f.color,
                                    bgColor = bg,
                                    fontSizeSp = f.sizeSp,
                                    align = curAlign,
                                    vAlign = curVAlign,
                                    wrapText = curWrap,
                                    borderTop = b[0],
                                    borderRight = b[1],
                                    borderBottom = b[2],
                                    borderLeft = b[3]
                                )
                            )
                            numFmtIds.add(curNumFmtId)
                        }
                        "fonts", "fills", "borders", "cellXfs", "cellStyleXfs" -> section = ""
                    }
                }
            }
        }
        return if (cellStyles.isEmpty()) {
            StyleBundle(listOf(defaultStyle), listOf(0), customFmts)
        } else {
            StyleBundle(cellStyles, numFmtIds, customFmts)
        }
    }

    private fun markBorder(arr: BooleanArray, side: String) {
        when (side) {
            "top" -> arr[0] = true
            "right" -> arr[1] = true
            "bottom" -> arr[2] = true
            "left" -> arr[3] = true
        }
    }

    private fun resolveXlsxColor(p: XmlPullParser, theme: Map<String, Int>): Int? {
        val rgb = ColorUtil.parseHex(p.attr("rgb"))
        var base = rgb
        if (base == null) {
            val themeIdx = p.attr("theme")?.toIntOrNull()
            if (themeIdx != null) {
                val slot = XLSX_THEME_ORDER.getOrNull(themeIdx)
                if (slot != null) base = theme[slot]
            }
        }
        if (base == null) return null
        val tint = p.attr("tint")?.toDoubleOrNull()
        return if (tint != null && tint != 0.0) ColorUtil.applyTint(base, tint) else base
    }

    // Excel's indexed theme order swaps 0/1 (lt1/dk1) and 2/3 (lt2/dk2)
    private val XLSX_THEME_ORDER = listOf(
        "lt1", "dk1", "lt2", "dk2",
        "accent1", "accent2", "accent3", "accent4", "accent5", "accent6",
        "hlink", "folHlink"
    )

    private fun parseSheet(
        zip: OoxmlZip,
        meta: SheetMeta,
        sharedStrings: List<String>,
        styles: StyleBundle,
        date1904: Boolean
    ): SheetModel {
        val p = zip.parseXml(meta.path) ?: return SheetModel(meta.name, 1, 1, emptyMap())
        val rowsMap = LinkedHashMap<Int, MutableMap<Int, CellData>>()
        val merges = ArrayList<MergedRange>()
        val colWidths = HashMap<Int, Float>()
        val rowHeights = HashMap<Int, Float>()
        var maxRow = 0
        var maxCol = 0
        var truncated = false

        var currentRow = -1
        var curCellRef: String? = null
        var curCellRow = 0
        var curCellCol = 0
        var curCellType = ""
        var curStyleIdx = 0
        var curVal: StringBuilder? = null
        var curFormula: StringBuilder? = null
        var curInlineStr: StringBuilder? = null
        var inCell = false
        var inV = false
        var inF = false
        var inIs = false
        var inT = false

        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> when (p.localTag()) {
                    "col" -> {
                        val min = p.attr("min")?.toIntOrNull()?.minus(1)
                        val max = p.attr("max")?.toIntOrNull()?.minus(1)
                        val widthChars = p.attr("width")?.toFloatOrNull()
                        if (min != null && max != null && widthChars != null && widthChars > 0f) {
                            val px = (widthChars * 7.8f + 12f).coerceIn(24f, 480f)
                            val clampedMax = max.coerceAtMost(Limits.MAX_SHEET_COLS - 1)
                            for (c in min.coerceAtLeast(0)..clampedMax) colWidths[c] = px
                        }
                    }
                    "row" -> {
                        val rAttr = p.attr("r")?.toIntOrNull()?.minus(1)
                        currentRow = rAttr ?: (currentRow + 1)
                        if (currentRow >= Limits.MAX_SHEET_ROWS) {
                            truncated = true
                            break
                        }
                        val ht = p.attr("ht")?.toFloatOrNull()
                        if (ht != null && ht > 0f) {
                            rowHeights[currentRow] = (ht * 1.45f).coerceIn(20f, 360f)
                        }
                    }
                    "c" -> {
                        inCell = true
                        curCellRef = p.attr("r")
                        val coords = curCellRef?.let { ExcelFormatUtil.cellRefToCoords(it) }
                        if (coords != null) {
                            curCellRow = coords.first
                            curCellCol = coords.second
                        } else {
                            curCellRow = currentRow.coerceAtLeast(0)
                            curCellCol = (rowsMap[curCellRow]?.keys?.maxOrNull() ?: -1) + 1
                        }
                        curCellType = p.attr("t").orEmpty()
                        curStyleIdx = p.attr("s")?.toIntOrNull() ?: 0
                        curVal = null; curFormula = null; curInlineStr = null
                    }
                    "v" -> if (inCell) { inV = true; curVal = StringBuilder() }
                    "f" -> if (inCell) { inF = true; curFormula = StringBuilder() }
                    "is" -> if (inCell) { inIs = true; curInlineStr = StringBuilder() }
                    "t" -> if (inIs) inT = true
                    "mergeCell" -> {
                        val ref = p.attr("ref")
                        if (ref != null && ref.contains(':')) {
                            val parts = ref.split(':')
                            val a = ExcelFormatUtil.cellRefToCoords(parts[0])
                            val b = ExcelFormatUtil.cellRefToCoords(parts[1])
                            if (a != null && b != null) {
                                merges.add(MergedRange(a.first, a.second, b.first, b.second))
                            }
                        }
                    }
                }
                XmlPullParser.TEXT -> {
                    val t = p.text.orEmpty()
                    if (inV) curVal?.append(t)
                    else if (inF) curFormula?.append(t)
                    else if (inIs && inT) curInlineStr?.append(t)
                }
                XmlPullParser.END_TAG -> when (p.localTag()) {
                    "v" -> inV = false
                    "f" -> inF = false
                    "t" -> inT = false
                    "is" -> inIs = false
                    "c" -> if (inCell) {
                        inCell = false
                        if (curCellRow < Limits.MAX_SHEET_ROWS && curCellCol < Limits.MAX_SHEET_COLS) {
                            val rawV = curVal?.toString().orEmpty()
                            val formula = curFormula?.toString()?.takeIf { it.isNotBlank() }
                            var isNum = false
                            val display = when (curCellType) {
                                "s" -> {
                                    val idx = rawV.toIntOrNull()
                                    if (idx != null) sharedStrings.getOrElse(idx) { "" } else ""
                                }
                                "inlineStr" -> curInlineStr?.toString().orEmpty()
                                "str" -> rawV
                                "b" -> if (rawV == "1") "TRUE" else "FALSE"
                                "e" -> rawV
                                else -> {
                                    if (rawV.isEmpty()) "" else {
                                        isNum = rawV.toDoubleOrNull() != null
                                        val fmtId = styles.numFmtIds.getOrElse(curStyleIdx) { 0 }
                                        val custom = styles.customFmts[fmtId]
                                        ExcelFormatUtil.formatNumeric(rawV, fmtId, custom, date1904)
                                    }
                                }
                            }
                            if (display.isNotEmpty() || formula != null || curStyleIdx != 0) {
                                val row = rowsMap.getOrPut(curCellRow) { HashMap() }
                                row[curCellCol] = CellData(
                                    row = curCellRow,
                                    col = curCellCol,
                                    displayText = display,
                                    formula = formula,
                                    isNumeric = isNum,
                                    styleIndex = curStyleIdx
                                )
                                if (curCellRow > maxRow) maxRow = curCellRow
                                if (curCellCol > maxCol) maxCol = curCellCol
                            }
                        } else if (curCellRow >= Limits.MAX_SHEET_ROWS) {
                            truncated = true
                        }
                    }
                }
            }
            if (truncated) break
        }

        merges.forEach {
            if (it.lastRow > maxRow) maxRow = it.lastRow.coerceAtMost(Limits.MAX_SHEET_ROWS - 1)
            if (it.lastCol > maxCol) maxCol = it.lastCol.coerceAtMost(Limits.MAX_SHEET_COLS - 1)
        }

        return SheetModel(
            name = meta.name,
            rowCount = (maxRow + 1).coerceAtLeast(1),
            colCount = (maxCol + 1).coerceAtLeast(1),
            rows = rowsMap,
            mergedRanges = merges,
            colWidthsPx = colWidths,
            rowHeightsPx = rowHeights,
            truncated = truncated
        )
    }
}
