package com.ryyz.docview.parser

import com.ryyz.docview.core.Limits
import com.ryyz.docview.core.TempCache
import com.ryyz.docview.model.WordDocument
import org.apache.poi.hwpf.HWPFDocument
import org.apache.poi.hwpf.usermodel.CharacterRun
import org.apache.poi.hwpf.usermodel.Paragraph
import org.apache.poi.hwpf.usermodel.Table
import java.io.File
import java.io.FileInputStream

object DocParser {
    private val COLOR_INDEX_MAP = mapOf(
        1 to 0xFF000000.toInt(),
        2 to 0xFF0000FF.toInt(),
        3 to 0xFF00FFFF.toInt(),
        4 to 0xFF00FF00.toInt(),
        5 to 0xFFFF00FF.toInt(),
        6 to 0xFFFF0000.toInt(),
        7 to 0xFFFFFF00.toInt(),
        8 to 0xFFFFFFFF.toInt(),
        9 to 0xFF000080.toInt(),
        10 to 0xFF008080.toInt(),
        11 to 0xFF008000.toInt(),
        12 to 0xFF800080.toInt(),
        13 to 0xFF800000.toInt(),
        14 to 0xFF808000.toInt(),
        15 to 0xFF808080.toInt(),
        16 to 0xFFC0C0C0.toInt()
    )

    fun parse(file: File, tempCache: TempCache): ParsedWordContent {
        FileInputStream(file).use { fis ->
            HWPFDocument(fis).use { doc ->
                val range = doc.range
                val picTable = runCatching { doc.picturesTable }.getOrNull()

                var pageW = 595.28f
                var pageH = 841.89f
                var mTop = 56.7f
                var mRight = 56.7f
                var mBottom = 56.7f
                var mLeft = 56.7f

                if (range.numSections() > 0) {
                    val s = range.getSection(0)
                    if (s.pageWidth > 0) pageW = s.pageWidth / 20f
                    if (s.pageHeight > 0) pageH = s.pageHeight / 20f
                    if (s.marginTop > 0) mTop = s.marginTop / 20f
                    if (s.marginRight > 0) mRight = s.marginRight / 20f
                    if (s.marginBottom > 0) mBottom = s.marginBottom / 20f
                    if (s.marginLeft > 0) mLeft = s.marginLeft / 20f
                }

                val html = StringBuilder(16 * 1024)
                val plain = StringBuilder()

                var pIdx = 0
                val totalParas = range.numParagraphs()
                while (pIdx < totalParas && plain.length < Limits.MAX_TEXT_CHARS_PER_DOC) {
                    val para = range.getParagraph(pIdx)
                    if (para.isInTable && para.tableLevel == 1) {
                        val table = runCatching { range.getTable(para) }.getOrNull()
                        if (table != null) {
                            html.append(renderTable(table, picTable, tempCache, plain))
                            pIdx += table.numParagraphs().coerceAtLeast(1)
                            continue
                        }
                    }
                    html.append(renderParagraph(para, picTable, tempCache, plain))
                    pIdx++
                }

                val meta = WordDocument(
                    pageWidthPt = pageW,
                    pageHeightPt = pageH,
                    marginTopPt = mTop,
                    marginRightPt = mRight,
                    marginBottomPt = mBottom,
                    marginLeftPt = mLeft,
                    plainTextPreview = plain.toString().take(4000)
                )
                return ParsedWordContent(meta, html.toString())
            }
        }
    }

    private fun renderTable(
        table: Table,
        picTable: org.apache.poi.hwpf.model.PicturesTable?,
        tempCache: TempCache,
        plain: StringBuilder
    ): String {
        val sb = StringBuilder("<table style=\"width:100%;\">")
        for (r in 0 until table.numRows()) {
            val row = table.getRow(r)
            sb.append("<tr>")
            for (c in 0 until row.numCells()) {
                val cell = row.getCell(c)
                sb.append("<td>")
                for (p in 0 until cell.numParagraphs()) {
                    sb.append(renderParagraph(cell.getParagraph(p), picTable, tempCache, plain))
                }
                sb.append("</td>")
            }
            sb.append("</tr>")
        }
        sb.append("</table>")
        return sb.toString()
    }

    private fun renderParagraph(
        para: Paragraph,
        picTable: org.apache.poi.hwpf.model.PicturesTable?,
        tempCache: TempCache,
        plain: StringBuilder
    ): String {
        val css = StringBuilder()
        when (para.justification) {
            1 -> css.append("text-align:center;")
            2 -> css.append("text-align:right;")
            3 -> css.append("text-align:justify;")
        }
        if (para.indentFromLeft > 0) css.append("margin-left:${(para.indentFromLeft / 20f).coerceAtMost(240f)}pt;")
        if (para.spacingBefore > 0) css.append("margin-top:${(para.spacingBefore / 20f).coerceAtMost(120f)}pt;")
        if (para.spacingAfter > 0) css.append("margin-bottom:${(para.spacingAfter / 20f).coerceAtMost(120f)}pt;")

        val content = StringBuilder()
        var hasContent = false
        for (i in 0 until para.numCharacterRuns()) {
            val run = para.getCharacterRun(i)
            if (picTable != null && runCatching { picTable.hasPicture(run) }.getOrDefault(false)) {
                val pic = runCatching { picTable.extractPicture(run, true) }.getOrNull()
                val bytes = pic?.content
                if (bytes != null && bytes.isNotEmpty() && bytes.size <= Limits.MAX_IMAGE_BYTES) {
                    val ext = imageExtFromNameOrBytes(pic.suggestFullFileName(), bytes)
                    if (ext in setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")) {
                        val fileName = tempCache.saveMedia(bytes, ext)
                        content.append("<img src=\"${WordHtmlBuilder.MEDIA_PREFIX}$fileName\" alt=\"\">")
                        hasContent = true
                        continue
                    }
                }
            }
            val cleaned = cleanDocText(run.text())
            if (cleaned.isNotEmpty()) {
                hasContent = true
                plain.append(cleaned)
                content.append(formatRun(run, cleaned))
            }
        }
        plain.append('\n')
        val styleAttr = if (css.isNotEmpty()) " style=\"$css\"" else ""
        val breakPrefix = if (para.pageBreakBefore()) "<div class=\"dv-page-break\"></div>" else ""
        return "$breakPrefix<p$styleAttr>${if (hasContent) content.toString() else "&nbsp;"}</p>"
    }

    private fun formatRun(run: CharacterRun, text: String): String {
        val css = StringBuilder()
        if (run.isBold) css.append("font-weight:bold;")
        if (run.isItalic) css.append("font-style:italic;")
        val deco = buildList {
            if (run.underlineCode != 0) add("underline")
            if (run.isStrikeThrough) add("line-through")
        }
        if (deco.isNotEmpty()) css.append("text-decoration:${deco.joinToString(" ")};")
        val colorRgb = run.ico24
        if (colorRgb != 0 && colorRgb != -1) {
            // HWPF ico24 stores BGR in low 24 bits
            val r = colorRgb and 0xFF
            val g = (colorRgb shr 8) and 0xFF
            val b = (colorRgb shr 16) and 0xFF
            if (!(r == 0 && g == 0 && b == 0)) {
                css.append(String.format("color:#%02X%02X%02X;", r, g, b))
            }
        } else {
            COLOR_INDEX_MAP[run.color]?.let {
                if (it != 0xFF000000.toInt()) css.append("color:${ColorUtil.toCssHex(it)};")
            }
        }
        val pt = (run.fontSize / 2f).coerceIn(6f, 96f)
        if (pt != 11f) css.append("font-size:${pt}pt;")

        var escaped = escapeHtml(text).replace("\t", "&emsp;").replace("\u000B", "<br>")
        if (run.subSuperScriptIndex.toInt() == 1) escaped = "<sup>$escaped</sup>"
        if (run.subSuperScriptIndex.toInt() == 2) escaped = "<sub>$escaped</sub>"
        return if (css.isNotEmpty()) "<span style=\"$css\">$escaped</span>" else escaped
    }

    private fun cleanDocText(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when {
                ch == '\r' || ch == '\u0007' || ch == '\u0001' || ch == '\u0008' || ch == '\u0013' || ch == '\u0014' || ch == '\u0015' -> Unit
                ch == '\u000C' -> Unit // form feed / page break
                ch == '\t' || ch == '\u000B' || ch.code >= 0x20 -> sb.append(ch)
            }
        }
        return sb.toString()
    }
}
