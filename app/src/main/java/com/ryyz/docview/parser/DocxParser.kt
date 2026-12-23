package com.ryyz.docview.parser

import com.ryyz.docview.core.Limits
import com.ryyz.docview.core.TempCache
import com.ryyz.docview.model.WordDocument
import org.xmlpull.v1.XmlPullParser
import java.io.File

data class ParsedWordContent(
    val meta: WordDocument,
    val bodyHtml: String
)

object DocxParser {
    private data class StyleDef(
        val basedOn: String? = null,
        val headingLevel: Int = 0,
        val bold: Boolean? = null,
        val italic: Boolean? = null,
        val colorHex: Int? = null,
        val sizeHalfPt: Int? = null,
        val align: String? = null,
        val font: String? = null
    )

    private data class RunStyle(
        var bold: Boolean = false,
        var italic: Boolean = false,
        var underline: Boolean = false,
        var strike: Boolean = false,
        var sup: Boolean = false,
        var sub: Boolean = false,
        var color: Int? = null,
        var bg: Int? = null,
        var sizeHalfPt: Int? = null,
        var font: String? = null
    )

    private data class ParaInfo(
        var styleId: String? = null,
        var align: String? = null,
        var indentLeftTwip: Int = 0,
        var firstLineTwip: Int = 0,
        var spaceBeforeTwip: Int = 0,
        var spaceAfterTwip: Int = 0,
        var bg: Int? = null,
        var numId: String? = null,
        var numLevel: Int = 0,
        var pageBreakBefore: Boolean = false
    )

    fun parse(file: File, tempCache: TempCache): ParsedWordContent {
        OoxmlZip(file).use { zip ->
            val rels = zip.readRels("word/_rels/document.xml.rels")
            val styles = parseStyles(zip)
            val numbering = parseNumbering(zip)
            val mediaMap = HashMap<String, String>() // rId -> saved filename

            val headerHtml = extractHeaderOrFooter(zip, rels, "header", mediaMap, tempCache)
            val footerHtml = extractHeaderOrFooter(zip, rels, "footer", mediaMap, tempCache)

            val docParser = zip.parseXml("word/document.xml")
                ?: return ParsedWordContent(WordDocument(), "<p>Dokumen tidak memiliki word/document.xml</p>")

            val html = StringBuilder(32 * 1024)
            val plain = StringBuilder()
            if (headerHtml.isNotEmpty()) {
                html.append("<div class=\"dv-header\">").append(headerHtml).append("</div>")
            }

            var pageW = 595.28f
            var pageH = 841.89f
            var mTop = 56.7f
            var mRight = 56.7f
            var mBottom = 56.7f
            var mLeft = 56.7f

            var inListTag: String? = null
            var ev = docParser.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    when (docParser.localTag()) {
                        "p" -> {
                            val rendered = parseParagraph(docParser, zip, rels, styles, numbering, mediaMap, tempCache, plain)
                            if (rendered.listTag != inListTag) {
                                if (inListTag != null) html.append("</$inListTag>")
                                if (rendered.listTag != null) html.append("<${rendered.listTag}>")
                                inListTag = rendered.listTag
                            }
                            html.append(rendered.html)
                        }
                        "tbl" -> {
                            if (inListTag != null) {
                                html.append("</$inListTag>")
                                inListTag = null
                            }
                            html.append(parseTable(docParser, zip, rels, styles, numbering, mediaMap, tempCache, plain))
                        }
                        "sectPr" -> {
                            val sect = parseSectPr(docParser)
                            sect.w?.let { pageW = it }
                            sect.h?.let { pageH = it }
                            sect.top?.let { mTop = it }
                            sect.right?.let { mRight = it }
                            sect.bottom?.let { mBottom = it }
                            sect.left?.let { mLeft = it }
                        }
                    }
                }
                if (plain.length > Limits.MAX_TEXT_CHARS_PER_DOC) break
                ev = docParser.next()
            }
            if (inListTag != null) html.append("</$inListTag>")
            if (footerHtml.isNotEmpty()) {
                html.append("<div class=\"dv-footer\">").append(footerHtml).append("</div>")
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

    private data class SectSizes(
        var w: Float? = null,
        var h: Float? = null,
        var top: Float? = null,
        var right: Float? = null,
        var bottom: Float? = null,
        var left: Float? = null
    )

    private fun parseSectPr(parser: XmlPullParser): SectSizes {
        val out = SectSizes()
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> {
                    depth++
                    when (parser.localTag()) {
                        "pgSz" -> {
                            parser.attr("w")?.toFloatOrNull()?.let { out.w = it / 20f }
                            parser.attr("h")?.toFloatOrNull()?.let { out.h = it / 20f }
                        }
                        "pgMar" -> {
                            parser.attr("top")?.toFloatOrNull()?.let { out.top = it / 20f }
                            parser.attr("right")?.toFloatOrNull()?.let { out.right = it / 20f }
                            parser.attr("bottom")?.toFloatOrNull()?.let { out.bottom = it / 20f }
                            parser.attr("left")?.toFloatOrNull()?.let { out.left = it / 20f }
                        }
                    }
                }
                XmlPullParser.END_TAG -> depth--
            }
        }
        return out
    }

    private data class RenderedPara(val html: String, val listTag: String?)

    private fun parseParagraph(
        parser: XmlPullParser,
        zip: OoxmlZip,
        rels: Map<String, OoxmlRel>,
        styles: Map<String, StyleDef>,
        numbering: Map<String, String>,
        mediaMap: MutableMap<String, String>,
        tempCache: TempCache,
        plain: StringBuilder
    ): RenderedPara {
        val pInfo = ParaInfo()
        val runsHtml = StringBuilder()
        var depth = 1
        var hyperlinkHref: String? = null
        var hasContent = false

        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> {
                    val tag = parser.localTag()
                    depth++
                    when (tag) {
                        "pPr" -> {
                            parsePPr(parser, pInfo)
                            depth-- // consumed matching END_TAG
                        }
                        "hyperlink" -> {
                            val rId = parser.rId()
                            val rel = if (rId != null) rels[rId] else null
                            hyperlinkHref = if (rel != null && rel.external && isSafeUrl(rel.target)) {
                                rel.target
                            } else null
                            if (hyperlinkHref != null) {
                                runsHtml.append("<a href=\"").append(escapeHtml(hyperlinkHref)).append("\">")
                            }
                        }
                        "r" -> {
                            val rHtml = parseRun(parser, zip, rels, styles, pInfo.styleId, mediaMap, tempCache, plain)
                            if (rHtml.isNotEmpty()) {
                                hasContent = true
                                runsHtml.append(rHtml)
                            }
                            depth-- // consumed
                        }
                        "fldChar" -> Unit
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.localTag() == "hyperlink" && hyperlinkHref != null) {
                        runsHtml.append("</a>")
                        hyperlinkHref = null
                    }
                    depth--
                }
            }
        }

        val resolved = resolveStyleChain(styles, pInfo.styleId)
        val css = StringBuilder()
        val align = mapAlign(pInfo.align ?: resolved.align)
        if (align != null) css.append("text-align:$align;")
        if (pInfo.indentLeftTwip > 0 && pInfo.numId == null) {
            css.append("margin-left:${twipToPt(pInfo.indentLeftTwip)}pt;")
        }
        if (pInfo.firstLineTwip > 0 && pInfo.numId == null) {
            css.append("text-indent:${twipToPt(pInfo.firstLineTwip)}pt;")
        }
        if (pInfo.spaceBeforeTwip > 0) css.append("margin-top:${twipToPt(pInfo.spaceBeforeTwip)}pt;")
        if (pInfo.spaceAfterTwip > 0) css.append("margin-bottom:${twipToPt(pInfo.spaceAfterTwip)}pt;")
        pInfo.bg?.let { css.append("background-color:${ColorUtil.toCssHex(it)};padding:2pt 4pt;") }

        val styleAttr = if (css.isNotEmpty()) " style=\"$css\"" else ""
        val breakPrefix = if (pInfo.pageBreakBefore) "<div class=\"dv-page-break\"></div>" else ""
        val content = if (hasContent) runsHtml.toString() else "&nbsp;"

        val listTag = if (pInfo.numId != null) {
            if (numbering[pInfo.numId] == "decimal") "ol" else "ul"
        } else null

        val outHtml = if (listTag != null) {
            "$breakPrefix<li$styleAttr>$content</li>"
        } else {
            val hLevel = resolved.headingLevel
            val tagName = if (hLevel in 1..6) "h$hLevel" else "p"
            "$breakPrefix<$tagName$styleAttr>$content</$tagName>"
        }
        plain.append('\n')
        return RenderedPara(outHtml, listTag)
    }

    private fun parsePPr(parser: XmlPullParser, info: ParaInfo) {
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> {
                    depth++
                    when (parser.localTag()) {
                        "pStyle" -> info.styleId = parser.attr("val")
                        "jc" -> info.align = parser.attr("val")
                        "ind" -> {
                            parser.attr("left")?.toIntOrNull()?.let { info.indentLeftTwip = it }
                            parser.attr("start")?.toIntOrNull()?.let { info.indentLeftTwip = it }
                            parser.attr("firstLine")?.toIntOrNull()?.let { info.firstLineTwip = it }
                        }
                        "spacing" -> {
                            parser.attr("before")?.toIntOrNull()?.let { info.spaceBeforeTwip = it }
                            parser.attr("after")?.toIntOrNull()?.let { info.spaceAfterTwip = it }
                        }
                        "shd" -> {
                            val fill = ColorUtil.parseHex(parser.attr("fill"))
                            if (fill != null && fill != 0xFFFFFFFF.toInt()) info.bg = fill
                        }
                        "numId" -> {
                            val v = parser.attr("val")
                            if (v != null && v != "0") info.numId = v
                        }
                        "ilvl" -> info.numLevel = parser.attr("val")?.toIntOrNull() ?: 0
                        "pageBreakBefore" -> {
                            val v = parser.attr("val")
                            if (v != "0" && v != "false") info.pageBreakBefore = true
                        }
                    }
                }
                XmlPullParser.END_TAG -> depth--
            }
        }
    }

    private fun parseRun(
        parser: XmlPullParser,
        zip: OoxmlZip,
        rels: Map<String, OoxmlRel>,
        styles: Map<String, StyleDef>,
        paraStyleId: String?,
        mediaMap: MutableMap<String, String>,
        tempCache: TempCache,
        plain: StringBuilder
    ): String {
        val base = resolveStyleChain(styles, paraStyleId)
        val rs = RunStyle(
            bold = base.bold ?: false,
            italic = base.italic ?: false,
            color = base.colorHex,
            sizeHalfPt = base.sizeHalfPt,
            font = base.font
        )
        val sb = StringBuilder()
        var depth = 1
        var hasText = false
        var pageBreak = false

        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> {
                    val tag = parser.localTag()
                    depth++
                    when (tag) {
                        "rPr" -> {
                            parseRPr(parser, rs, styles)
                            depth-- // consumed
                        }
                        "t" -> {
                            val text = readElementText(parser)
                            depth-- // readElementText consumes END_TAG
                            if (text.isNotEmpty()) {
                                hasText = true
                                plain.append(text)
                                sb.append(escapeHtml(text))
                            }
                        }
                        "tab" -> {
                            hasText = true
                            plain.append('\t')
                            sb.append("&emsp;")
                        }
                        "br" -> {
                            if (parser.attr("type") == "page") {
                                pageBreak = true
                            } else {
                                hasText = true
                                plain.append('\n')
                                sb.append("<br>")
                            }
                        }
                        "blip" -> {
                            val rId = parser.attr("embed") ?: parser.attr("link")
                            if (rId != null) {
                                val imgHtml = renderImage(rId, zip, rels, mediaMap, tempCache)
                                if (imgHtml != null) {
                                    hasText = true
                                    sb.append(imgHtml)
                                }
                            }
                        }
                        "imagedata" -> {
                            val rId = parser.rId()
                            if (rId != null) {
                                val imgHtml = renderImage(rId, zip, rels, mediaMap, tempCache)
                                if (imgHtml != null) {
                                    hasText = true
                                    sb.append(imgHtml)
                                }
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> depth--
            }
        }

        val prefix = if (pageBreak) "<div class=\"dv-page-break\"></div>" else ""
        if (!hasText) return prefix

        val css = StringBuilder()
        if (rs.bold) css.append("font-weight:bold;")
        if (rs.italic) css.append("font-style:italic;")
        val deco = buildList {
            if (rs.underline) add("underline")
            if (rs.strike) add("line-through")
        }
        if (deco.isNotEmpty()) css.append("text-decoration:${deco.joinToString(" ")};")
        rs.color?.let { css.append("color:${ColorUtil.toCssHex(it)};") }
        rs.bg?.let { css.append("background-color:${ColorUtil.toCssHex(it)};") }
        rs.sizeHalfPt?.let {
            val pt = (it / 2f).coerceIn(6f, 96f)
            css.append("font-size:${pt}pt;")
        }
        rs.font?.let { f ->
            val safeFont = f.replace(Regex("[^a-zA-Z0-9 _-]"), "").trim()
            if (safeFont.isNotEmpty()) css.append("font-family:'$safeFont',serif;")
        }

        var inner = sb.toString()
        if (rs.sup) inner = "<sup>$inner</sup>"
        if (rs.sub) inner = "<sub>$inner</sub>"
        return if (css.isNotEmpty()) {
            "$prefix<span style=\"$css\">$inner</span>"
        } else {
            "$prefix$inner"
        }
    }

    private fun parseRPr(parser: XmlPullParser, rs: RunStyle, styles: Map<String, StyleDef>) {
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> {
                    depth++
                    when (parser.localTag()) {
                        "rStyle" -> {
                            val sd = resolveStyleChain(styles, parser.attr("val"))
                            sd.bold?.let { rs.bold = it }
                            sd.italic?.let { rs.italic = it }
                            sd.colorHex?.let { rs.color = it }
                            sd.sizeHalfPt?.let { rs.sizeHalfPt = it }
                            sd.font?.let { rs.font = it }
                        }
                        "b" -> rs.bold = parser.attr("val").let { it != "0" && it != "false" }
                        "i" -> rs.italic = parser.attr("val").let { it != "0" && it != "false" }
                        "u" -> rs.underline = parser.attr("val").let { it != "none" && it != "0" }
                        "strike", "dstrike" -> rs.strike = parser.attr("val").let { it != "0" && it != "false" }
                        "vertAlign" -> {
                            when (parser.attr("val")) {
                                "superscript" -> rs.sup = true
                                "subscript" -> rs.sub = true
                            }
                        }
                        "color" -> ColorUtil.parseHex(parser.attr("val"))?.let { rs.color = it }
                        "highlight" -> ColorUtil.parseHex(parser.attr("val"))?.let { rs.bg = it }
                        "shd" -> {
                            val fill = ColorUtil.parseHex(parser.attr("fill"))
                            if (fill != null && fill != 0xFFFFFFFF.toInt()) rs.bg = fill
                        }
                        "sz" -> parser.attr("val")?.toIntOrNull()?.let { rs.sizeHalfPt = it }
                        "rFonts" -> {
                            rs.font = parser.attr("ascii") ?: parser.attr("hAnsi") ?: rs.font
                        }
                    }
                }
                XmlPullParser.END_TAG -> depth--
            }
        }
    }

    private fun renderImage(
        rId: String,
        zip: OoxmlZip,
        rels: Map<String, OoxmlRel>,
        mediaMap: MutableMap<String, String>,
        tempCache: TempCache
    ): String? {
        val existing = mediaMap[rId]
        if (existing != null) {
            return "<img src=\"${WordHtmlBuilder.MEDIA_PREFIX}$existing\" alt=\"\">"
        }
        val rel = rels[rId] ?: return null
        if (rel.external) return null
        val bytes = runCatching { zip.readBytes(rel.target, Limits.MAX_IMAGE_BYTES.toLong()) }.getOrNull() ?: return null
        if (bytes.isEmpty()) return null
        val ext = imageExtFromNameOrBytes(rel.target, bytes)
        if (ext !in setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")) return null
        val name = tempCache.saveMedia(bytes, ext)
        mediaMap[rId] = name
        return "<img src=\"${WordHtmlBuilder.MEDIA_PREFIX}$name\" alt=\"\">"
    }

    private data class RawCell(
        val html: String,
        val colSpan: Int,
        val vMerge: String?, // "restart" | "continue" | null
        val bg: Int?,
        val widthPt: Float?
    )

    private fun parseTable(
        parser: XmlPullParser,
        zip: OoxmlZip,
        rels: Map<String, OoxmlRel>,
        styles: Map<String, StyleDef>,
        numbering: Map<String, String>,
        mediaMap: MutableMap<String, String>,
        tempCache: TempCache,
        plain: StringBuilder
    ): String {
        val rows = ArrayList<MutableList<RawCell>>()
        var noBorders = false
        var tableWidthPct = false
        var depth = 1

        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> {
                    val tag = parser.localTag()
                    depth++
                    when (tag) {
                        "tblBorders" -> {
                            noBorders = isTableBorderless(parser)
                            depth-- // consumed
                        }
                        "tblW" -> {
                            if (parser.attr("type") == "pct") tableWidthPct = true
                        }
                        "tr" -> {
                            rows.add(parseTableRow(parser, zip, rels, styles, numbering, mediaMap, tempCache, plain))
                            depth-- // consumed
                        }
                    }
                }
                XmlPullParser.END_TAG -> depth--
            }
        }

        // Compute rowSpan for vertical merges
        val maxCols = rows.maxOfOrNull { row -> row.sumOf { it.colSpan } } ?: 0
        val rowSpans = Array(rows.size) { IntArray(rows[it].size) { 1 } }
        val hidden = Array(rows.size) { BooleanArray(rows[it].size) }
        val gridOwner = arrayOfNulls<Pair<Int, Int>>(maxCols.coerceAtLeast(1))

        for (r in rows.indices) {
            var colCursor = 0
            val row = rows[r]
            for (c in row.indices) {
                val cell = row[c]
                when (cell.vMerge) {
                    "continue" -> {
                        val owner = if (colCursor < gridOwner.size) gridOwner[colCursor] else null
                        if (owner != null) {
                            hidden[r][c] = true
                            rowSpans[owner.first][owner.second]++
                        }
                    }
                    "restart" -> {
                        for (k in 0 until cell.colSpan) {
                            if (colCursor + k < gridOwner.size) gridOwner[colCursor + k] = r to c
                        }
                    }
                    else -> {
                        for (k in 0 until cell.colSpan) {
                            if (colCursor + k < gridOwner.size) gridOwner[colCursor + k] = null
                        }
                    }
                }
                colCursor += cell.colSpan
            }
        }

        val sb = StringBuilder()
        val cls = if (noBorders) " class=\"dv-noborder\"" else ""
        val wStyle = if (tableWidthPct || rows.isNotEmpty()) " style=\"width:100%;\"" else ""
        sb.append("<table$cls$wStyle>")
        for (r in rows.indices) {
            sb.append("<tr>")
            val row = rows[r]
            for (c in row.indices) {
                if (hidden[r][c]) continue
                val cell = row[c]
                val attrs = StringBuilder()
                if (cell.colSpan > 1) attrs.append(" colspan=\"${cell.colSpan}\"")
                if (rowSpans[r][c] > 1) attrs.append(" rowspan=\"${rowSpans[r][c]}\"")
                val css = StringBuilder()
                cell.bg?.let { css.append("background-color:${ColorUtil.toCssHex(it)};") }
                cell.widthPt?.let { if (!tableWidthPct) css.append("width:${it}pt;") }
                if (css.isNotEmpty()) attrs.append(" style=\"$css\"")
                sb.append("<td$attrs>").append(cell.html).append("</td>")
            }
            sb.append("</tr>")
        }
        sb.append("</table>")
        return sb.toString()
    }

    private fun isTableBorderless(parser: XmlPullParser): Boolean {
        var sawAny = false
        var allNone = true
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> {
                    depth++
                    val tag = parser.localTag()
                    if (tag in setOf("top", "left", "bottom", "right", "insideH", "insideV")) {
                        sawAny = true
                        val v = parser.attr("val")
                        if (v != null && v != "none" && v != "nil") allNone = false
                    }
                }
                XmlPullParser.END_TAG -> depth--
            }
        }
        return sawAny && allNone
    }

    private fun parseTableRow(
        parser: XmlPullParser,
        zip: OoxmlZip,
        rels: Map<String, OoxmlRel>,
        styles: Map<String, StyleDef>,
        numbering: Map<String, String>,
        mediaMap: MutableMap<String, String>,
        tempCache: TempCache,
        plain: StringBuilder
    ): MutableList<RawCell> {
        val cells = mutableListOf<RawCell>()
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> {
                    depth++
                    if (parser.localTag() == "tc") {
                        cells.add(parseTableCell(parser, zip, rels, styles, numbering, mediaMap, tempCache, plain))
                        depth-- // consumed
                    }
                }
                XmlPullParser.END_TAG -> depth--
            }
        }
        return cells
    }

    private fun parseTableCell(
        parser: XmlPullParser,
        zip: OoxmlZip,
        rels: Map<String, OoxmlRel>,
        styles: Map<String, StyleDef>,
        numbering: Map<String, String>,
        mediaMap: MutableMap<String, String>,
        tempCache: TempCache,
        plain: StringBuilder
    ): RawCell {
        var colSpan = 1
        var vMerge: String? = null
        var bg: Int? = null
        var widthPt: Float? = null
        val html = StringBuilder()
        var inList: String? = null
        var depth = 1

        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> {
                    val tag = parser.localTag()
                    depth++
                    when (tag) {
                        "gridSpan" -> colSpan = parser.attr("val")?.toIntOrNull()?.coerceIn(1, 100) ?: 1
                        "vMerge" -> {
                            val v = parser.attr("val")
                            vMerge = if (v == "restart") "restart" else "continue"
                        }
                        "shd" -> {
                            val fill = ColorUtil.parseHex(parser.attr("fill"))
                            if (fill != null && fill != 0xFFFFFFFF.toInt()) bg = fill
                        }
                        "tcW" -> {
                            if (parser.attr("type") == "dxa" || parser.attr("type") == null) {
                                parser.attr("w")?.toFloatOrNull()?.let { widthPt = it / 20f }
                            }
                        }
                        "p" -> {
                            val rendered = parseParagraph(parser, zip, rels, styles, numbering, mediaMap, tempCache, plain)
                            if (rendered.listTag != inList) {
                                if (inList != null) html.append("</$inList>")
                                if (rendered.listTag != null) html.append("<${rendered.listTag}>")
                                inList = rendered.listTag
                            }
                            html.append(rendered.html)
                            depth-- // consumed
                        }
                        "tbl" -> {
                            if (inList != null) {
                                html.append("</$inList>")
                                inList = null
                            }
                            html.append(parseTable(parser, zip, rels, styles, numbering, mediaMap, tempCache, plain))
                            depth-- // consumed
                        }
                    }
                }
                XmlPullParser.END_TAG -> depth--
            }
        }
        if (inList != null) html.append("</$inList>")
        return RawCell(html.toString(), colSpan, vMerge, bg, widthPt)
    }

    private fun extractHeaderOrFooter(
        zip: OoxmlZip,
        rels: Map<String, OoxmlRel>,
        kind: String,
        mediaMap: MutableMap<String, String>,
        tempCache: TempCache
    ): String {
        val rel = rels.values.firstOrNull {
            !it.external && it.type.endsWith("/$kind") && zip.hasEntry(it.target)
        } ?: return ""
        val p = zip.parseXml(rel.target) ?: return ""
        val relsDir = rel.target.substringBeforeLast('/', "")
        val relsName = rel.target.substringAfterLast('/')
        val subRels = zip.readRels("$relsDir/_rels/$relsName.rels")
        val sb = StringBuilder()
        val dummy = StringBuilder()
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.START_TAG && p.localTag() == "p") {
                val r = parseParagraph(p, zip, subRels, emptyMap(), emptyMap(), mediaMap, tempCache, dummy)
                if (dummy.isNotBlank()) {
                    sb.append(r.html)
                }
            }
        }
        return if (dummy.isBlank()) "" else sb.toString()
    }

    private fun parseStyles(zip: OoxmlZip): Map<String, StyleDef> {
        val parser = zip.parseXml("word/styles.xml") ?: return emptyMap()
        val map = HashMap<String, StyleDef>()
        var currentId: String? = null
        var basedOn: String? = null
        var headingLevel = 0
        var bold: Boolean? = null
        var italic: Boolean? = null
        var color: Int? = null
        var sz: Int? = null
        var align: String? = null
        var font: String? = null

        while (true) {
            when (parser.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> {
                    when (parser.localTag()) {
                        "style" -> {
                            currentId = parser.attr("styleId")
                            basedOn = null; headingLevel = 0; bold = null; italic = null
                            color = null; sz = null; align = null; font = null
                        }
                        "name" -> if (currentId != null) {
                            val n = parser.attr("val")?.lowercase().orEmpty()
                            Regex("heading\\s*([1-6])").find(n)?.groupValues?.get(1)?.toIntOrNull()?.let {
                                headingLevel = it
                            }
                            if (n == "title") headingLevel = 1
                            if (n == "subtitle") headingLevel = 2
                        }
                        "basedOn" -> if (currentId != null) basedOn = parser.attr("val")
                        "outlineLvl" -> if (currentId != null && headingLevel == 0) {
                            val lvl = parser.attr("val")?.toIntOrNull()
                            if (lvl != null && lvl in 0..5) headingLevel = lvl + 1
                        }
                        "b" -> if (currentId != null) bold = parser.attr("val").let { it != "0" && it != "false" }
                        "i" -> if (currentId != null) italic = parser.attr("val").let { it != "0" && it != "false" }
                        "color" -> if (currentId != null) ColorUtil.parseHex(parser.attr("val"))?.let { color = it }
                        "sz" -> if (currentId != null) parser.attr("val")?.toIntOrNull()?.let { sz = it }
                        "jc" -> if (currentId != null) align = parser.attr("val")
                        "rFonts" -> if (currentId != null) font = parser.attr("ascii") ?: parser.attr("hAnsi") ?: font
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.localTag() == "style" && currentId != null) {
                        map[currentId] = StyleDef(basedOn, headingLevel, bold, italic, color, sz, align, font)
                        currentId = null
                    }
                }
            }
        }
        return map
    }

    private fun resolveStyleChain(styles: Map<String, StyleDef>, styleId: String?): StyleDef {
        if (styleId == null) return StyleDef()
        var cur = styles[styleId] ?: return StyleDef()
        var heading = cur.headingLevel
        var bold = cur.bold
        var italic = cur.italic
        var color = cur.colorHex
        var sz = cur.sizeHalfPt
        var align = cur.align
        var font = cur.font
        var hops = 0
        while (cur.basedOn != null && hops < 8) {
            cur = styles[cur.basedOn] ?: break
            if (heading == 0) heading = cur.headingLevel
            if (bold == null) bold = cur.bold
            if (italic == null) italic = cur.italic
            if (color == null) color = cur.colorHex
            if (sz == null) sz = cur.sizeHalfPt
            if (align == null) align = cur.align
            if (font == null) font = cur.font
            hops++
        }
        return StyleDef(null, heading, bold, italic, color, sz, align, font)
    }

    private fun parseNumbering(zip: OoxmlZip): Map<String, String> {
        val parser = zip.parseXml("word/numbering.xml") ?: return emptyMap()
        val abstractFmt = HashMap<String, String>()
        val numToAbstract = HashMap<String, String>()
        var currentAbstract: String? = null
        var currentNum: String? = null
        var sawLvl0 = false

        while (true) {
            when (parser.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> {
                    when (parser.localTag()) {
                        "abstractNum" -> {
                            currentAbstract = parser.attr("abstractNumId")
                            sawLvl0 = false
                        }
                        "lvl" -> {
                            if (currentAbstract != null) sawLvl0 = parser.attr("ilvl") == "0"
                        }
                        "numFmt" -> {
                            if (currentAbstract != null && sawLvl0) {
                                abstractFmt[currentAbstract] = parser.attr("val").orEmpty()
                            }
                        }
                        "num" -> currentNum = parser.attr("numId")
                        "abstractNumId" -> {
                            if (currentNum != null) {
                                parser.attr("val")?.let { numToAbstract[currentNum] = it }
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.localTag()) {
                        "abstractNum" -> currentAbstract = null
                        "num" -> currentNum = null
                    }
                }
            }
        }
        return numToAbstract.mapValues { (_, absId) -> abstractFmt[absId] ?: "bullet" }
    }

    private fun readElementText(parser: XmlPullParser): String {
        val sb = StringBuilder()
        while (true) {
            when (parser.next()) {
                XmlPullParser.TEXT -> sb.append(parser.text.orEmpty())
                XmlPullParser.END_TAG, XmlPullParser.END_DOCUMENT -> return sb.toString()
            }
        }
    }

    private fun mapAlign(jc: String?): String? = when (jc?.lowercase()) {
        "center" -> "center"
        "right", "end" -> "right"
        "both", "distribute" -> "justify"
        "left", "start" -> "left"
        else -> null
    }

    private fun twipToPt(twip: Int): Float = (twip / 20f).coerceIn(0f, 300f)

    private fun isSafeUrl(url: String): Boolean {
        val l = url.trim().lowercase()
        return l.startsWith("https://") || l.startsWith("http://") || l.startsWith("mailto:")
    }
}
