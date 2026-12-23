package com.ryyz.docview.parser

import com.ryyz.docview.core.Limits
import com.ryyz.docview.core.TempCache
import com.ryyz.docview.model.PresentationModel
import com.ryyz.docview.model.SlideAlign
import com.ryyz.docview.model.SlideElement
import com.ryyz.docview.model.SlideModel
import com.ryyz.docview.model.SlideParagraph
import com.ryyz.docview.model.SlideRun
import com.ryyz.docview.model.SlideShapeKind
import com.ryyz.docview.model.SlideTableCell
import com.ryyz.docview.model.SlideVAlign
import org.xmlpull.v1.XmlPullParser
import java.io.File

object PptxParser {
    private const val EMU_PER_PT = 12700f

    private data class PlaceholderRect(val x: Float, val y: Float, val w: Float, val h: Float)

    fun parse(file: File, tempCache: TempCache): PresentationModel {
        OoxmlZip(file).use { zip ->
            val theme = parseThemeColors(zip, "ppt/theme/theme1.xml")
            val presRels = zip.readRels("ppt/_rels/presentation.xml.rels")
            val (widthPt, heightPt, slidePaths) = parsePresentation(zip, presRels)
            val mediaCache = HashMap<String, String>()
            val slides = ArrayList<SlideModel>()
            val truncated = slidePaths.size > Limits.MAX_SLIDES
            val limitPaths = slidePaths.take(Limits.MAX_SLIDES)

            limitPaths.forEachIndexed { idx, slidePath ->
                val slide = runCatching { parseSlide(zip, slidePath, idx, theme, mediaCache, tempCache) }
                    .getOrElse { SlideModel(idx, elements = emptyList()) }
                slides.add(slide)
            }
            return PresentationModel(
                widthPt = widthPt,
                heightPt = heightPt,
                slides = slides.ifEmpty { listOf(SlideModel(0, elements = emptyList())) },
                truncated = truncated
            )
        }
    }

    private fun parsePresentation(
        zip: OoxmlZip,
        rels: Map<String, OoxmlRel>
    ): Triple<Float, Float, List<String>> {
        val p = zip.parseXml("ppt/presentation.xml") ?: return Triple(720f, 405f, emptyList())
        var w = 720f
        var h = 405f
        val paths = ArrayList<String>()
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.START_TAG) {
                when (p.localTag()) {
                    "sldSz" -> {
                        p.attr("cx")?.toFloatOrNull()?.let { w = (it / EMU_PER_PT).coerceIn(100f, 2000f) }
                        p.attr("cy")?.toFloatOrNull()?.let { h = (it / EMU_PER_PT).coerceIn(100f, 2000f) }
                    }
                    "sldId" -> {
                        val rId = p.rId()
                        val target = if (rId != null) rels[rId]?.target else null
                        if (target != null && zip.hasEntry(target)) {
                            paths.add(target)
                        }
                    }
                }
            }
        }
        return Triple(w, h, paths)
    }

    private fun parseSlide(
        zip: OoxmlZip,
        slidePath: String,
        index: Int,
        theme: Map<String, Int>,
        mediaCache: MutableMap<String, String>,
        tempCache: TempCache
    ): SlideModel {
        val dir = slidePath.substringBeforeLast('/', "")
        val name = slidePath.substringAfterLast('/')
        val rels = zip.readRels("$dir/_rels/$name.rels")

        // Inherit background and placeholder frames from layout -> master (one level each)
        val layoutRel = rels.values.firstOrNull { !it.external && it.type.endsWith("/slideLayout") }
        var bgSolid = 0xFFFFFFFF.toInt()
        var bgGradEnd = 0
        var bgImage: String? = null
        val placeholderMap = HashMap<String, PlaceholderRect>()

        if (layoutRel != null && zip.hasEntry(layoutRel.target)) {
            val lDir = layoutRel.target.substringBeforeLast('/', "")
            val lName = layoutRel.target.substringAfterLast('/')
            val lRels = zip.readRels("$lDir/_rels/$lName.rels")
            val masterRel = lRels.values.firstOrNull { !it.external && it.type.endsWith("/slideMaster") }
            if (masterRel != null && zip.hasEntry(masterRel.target)) {
                val mDir = masterRel.target.substringBeforeLast('/', "")
                val mName = masterRel.target.substringAfterLast('/')
                val mRels = zip.readRels("$mDir/_rels/$mName.rels")
                val mBg = readBgAndPlaceholders(zip, masterRel.target, mRels, theme, mediaCache, tempCache, placeholderMap)
                if (mBg.first != 0) bgSolid = mBg.first
                bgGradEnd = mBg.second
                if (mBg.third != null) bgImage = mBg.third
            }
            val lBg = readBgAndPlaceholders(zip, layoutRel.target, lRels, theme, mediaCache, tempCache, placeholderMap)
            if (lBg.first != 0) bgSolid = lBg.first
            if (lBg.second != 0) bgGradEnd = lBg.second
            if (lBg.third != null) bgImage = lBg.third
        }

        val p = zip.parseXml(slidePath) ?: return SlideModel(index, bgSolid, bgGradEnd, bgImage, emptyList())
        val elements = ArrayList<SlideElement>()
        var titleText = ""

        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                when (p.localTag()) {
                    "bg" -> {
                        val parsedBg = parseBg(p, zip, rels, theme, mediaCache, tempCache)
                        if (parsedBg.first != 0) { bgSolid = parsedBg.first; bgGradEnd = parsedBg.second }
                        if (parsedBg.third != null) bgImage = parsedBg.third
                    }
                    "sp" -> {
                        val (shape, isTitle) = parseShape(p, theme, placeholderMap)
                        if (shape != null) {
                            elements.add(shape)
                            if (isTitle && titleText.isEmpty()) {
                                titleText = shape.paragraphs.joinToString(" ") { para ->
                                    para.runs.joinToString("") { it.text }
                                }.trim()
                            }
                        }
                    }
                    "pic" -> parsePicture(p, zip, rels, mediaCache, tempCache)?.let { elements.add(it) }
                    "graphicFrame" -> parseTableFrame(p, theme)?.let { elements.add(it) }
                }
            }
            ev = p.next()
        }

        return SlideModel(
            index = index,
            bgColor = bgSolid,
            bgGradientEndColor = bgGradEnd,
            bgImageFileName = bgImage,
            elements = elements,
            title = titleText
        )
    }

    private fun readBgAndPlaceholders(
        zip: OoxmlZip,
        xmlPath: String,
        rels: Map<String, OoxmlRel>,
        theme: Map<String, Int>,
        mediaCache: MutableMap<String, String>,
        tempCache: TempCache,
        placeholders: MutableMap<String, PlaceholderRect>
    ): Triple<Int, Int, String?> {
        val p = zip.parseXml(xmlPath) ?: return Triple(0, 0, null)
        var bgSolid = 0
        var bgGrad = 0
        var bgImg: String? = null
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.START_TAG) {
                when (p.localTag()) {
                    "bg" -> {
                        val b = parseBg(p, zip, rels, theme, mediaCache, tempCache)
                        if (b.first != 0) bgSolid = b.first
                        if (b.second != 0) bgGrad = b.second
                        if (b.third != null) bgImg = b.third
                    }
                    "sp" -> {
                        val ph = readPlaceholderRect(p)
                        if (ph != null) placeholders[ph.first] = ph.second
                    }
                }
            }
        }
        return Triple(bgSolid, bgGrad, bgImg)
    }

    private fun readPlaceholderRect(p: XmlPullParser): Pair<String, PlaceholderRect>? {
        var phKey: String? = null
        var x = 0f; var y = 0f; var w = 0f; var h = 0f
        var depth = 1
        while (depth > 0) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> {
                    depth++
                    when (p.localTag()) {
                        "ph" -> {
                            val type = p.attr("type") ?: "body"
                            val idx = p.attr("idx") ?: ""
                            phKey = "$type:$idx"
                        }
                        "off" -> {
                            x = (p.attr("x")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                            y = (p.attr("y")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                        }
                        "ext" -> {
                            w = (p.attr("cx")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                            h = (p.attr("cy")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                        }
                    }
                }
                XmlPullParser.END_TAG -> depth--
            }
        }
        return if (phKey != null && w > 0f && h > 0f) phKey to PlaceholderRect(x, y, w, h) else null
    }

    private fun parseBg(
        p: XmlPullParser,
        zip: OoxmlZip,
        rels: Map<String, OoxmlRel>,
        theme: Map<String, Int>,
        mediaCache: MutableMap<String, String>,
        tempCache: TempCache
    ): Triple<Int, Int, String?> {
        var solid = 0
        var gradEnd = 0
        var img: String? = null
        var depth = 1
        var inSolid = false
        var inGrad = false
        val gradColors = ArrayList<Int>()
        while (depth > 0) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> {
                    val tag = p.localTag()
                    depth++
                    when (tag) {
                        "solidFill" -> inSolid = true
                        "gradFill" -> inGrad = true
                        "blip" -> {
                            val rId = p.attr("embed")
                            if (rId != null) {
                                img = loadMedia(rId, zip, rels, mediaCache, tempCache)
                            }
                        }
                        "srgbClr", "schemeClr" -> {
                            val col = resolvePptxColor(p, theme)
                            if (col != null) {
                                if (inSolid && solid == 0) solid = col
                                if (inGrad) gradColors.add(col)
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val tag = p.localTag()
                    if (tag == "solidFill") inSolid = false
                    if (tag == "gradFill") inGrad = false
                    depth--
                }
            }
        }
        if (gradColors.size >= 2 && solid == 0) {
            solid = gradColors.first()
            gradEnd = gradColors.last()
        } else if (gradColors.size == 1 && solid == 0) {
            solid = gradColors.first()
        }
        return Triple(solid, gradEnd, img)
    }

    private fun parseShape(
        p: XmlPullParser,
        theme: Map<String, Int>,
        placeholders: Map<String, PlaceholderRect>
    ): Pair<SlideElement.Shape?, Boolean> {
        var x = 0f; var y = 0f; var w = 0f; var h = 0f
        var rot = 0f
        var kind = SlideShapeKind.RECT
        var fill = 0
        var gradEnd = 0
        var stroke = 0
        var strokePt = 1f
        var vAlign = SlideVAlign.TOP
        var isTitle = false
        var phKey: String? = null
        val paragraphs = ArrayList<SlideParagraph>()

        var inSpPr = false
        var inSolid = false
        var inGrad = false
        var inLn = false
        var inTxBody = false
        val gradCols = ArrayList<Int>()
        var depth = 1

        while (depth > 0) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> {
                    val tag = p.localTag()
                    depth++
                    when (tag) {
                        "ph" -> {
                            val t = p.attr("type") ?: "body"
                            val idx = p.attr("idx") ?: ""
                            phKey = "$t:$idx"
                            if (t == "title" || t == "ctrTitle") isTitle = true
                        }
                        "spPr" -> inSpPr = true
                        "xfrm" -> if (inSpPr) {
                            p.attr("rot")?.toFloatOrNull()?.let { rot = it / 60000f }
                        }
                        "off" -> if (inSpPr) {
                            x = (p.attr("x")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                            y = (p.attr("y")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                        }
                        "ext" -> if (inSpPr) {
                            w = (p.attr("cx")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                            h = (p.attr("cy")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                        }
                        "prstGeom" -> if (inSpPr) {
                            kind = when (p.attr("prst")) {
                                "roundRect" -> SlideShapeKind.ROUND_RECT
                                "ellipse" -> SlideShapeKind.ELLIPSE
                                "line", "straightConnector1" -> SlideShapeKind.LINE
                                else -> SlideShapeKind.RECT
                            }
                        }
                        "solidFill" -> if (inSpPr) inSolid = true
                        "gradFill" -> if (inSpPr) inGrad = true
                        "ln" -> if (inSpPr) {
                            inLn = true
                            p.attr("w")?.toFloatOrNull()?.let { strokePt = (it / EMU_PER_PT).coerceIn(0.5f, 8f) }
                        }
                        "srgbClr", "schemeClr" -> if (inSpPr) {
                            val col = resolvePptxColor(p, theme)
                            if (col != null) {
                                when {
                                    inLn && stroke == 0 -> stroke = col
                                    inSolid && !inLn && fill == 0 -> fill = col
                                    inGrad && !inLn -> gradCols.add(col)
                                }
                            }
                        }
                        "txBody" -> inTxBody = true
                        "bodyPr" -> if (inTxBody) {
                            vAlign = when (p.attr("anchor")) {
                                "ctr" -> SlideVAlign.MIDDLE
                                "b" -> SlideVAlign.BOTTOM
                                else -> SlideVAlign.TOP
                            }
                        }
                        "p" -> if (inTxBody) {
                            paragraphs.add(parseParagraph(p, theme, if (isTitle) 28f else 16f))
                            depth-- // consumed
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (p.localTag()) {
                        "spPr" -> inSpPr = false
                        "solidFill" -> inSolid = false
                        "gradFill" -> inGrad = false
                        "ln" -> inLn = false
                        "txBody" -> inTxBody = false
                    }
                    depth--
                }
            }
        }

        if ((w <= 0f || h <= 0f) && phKey != null) {
            val ph = placeholders[phKey]
                ?: placeholders.entries.firstOrNull { it.key.startsWith(phKey.substringBefore(':') + ":") }?.value
            if (ph != null) {
                x = ph.x; y = ph.y; w = ph.w; h = ph.h
            }
        }
        if (gradCols.size >= 2 && fill == 0) {
            fill = gradCols.first(); gradEnd = gradCols.last()
        }
        if (w <= 0f && h <= 0f) return null to isTitle
        if (paragraphs.isEmpty() && fill == 0 && stroke == 0) return null to isTitle
        return SlideElement.Shape(
            x = x, y = y, w = w, h = h,
            kind = kind,
            fillColor = fill,
            gradientEndColor = gradEnd,
            strokeColor = stroke,
            strokeWidthPt = strokePt,
            paragraphs = paragraphs,
            vAlign = vAlign,
            rotationDeg = rot
        ) to isTitle
    }

    private fun parseParagraph(p: XmlPullParser, theme: Map<String, Int>, defaultPt: Float): SlideParagraph {
        val runs = ArrayList<SlideRun>()
        var align = SlideAlign.LEFT
        var bullet: String? = null
        var inRun = false
        var inRPr = false
        var inSolid = false
        var runSize = defaultPt
        var runBold = false
        var runItalic = false
        var runUnderline = false
        var runColor = 0xFF181C20.toInt()
        val runText = StringBuilder()
        var inT = false
        var depth = 1

        while (depth > 0) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> {
                    val tag = p.localTag()
                    depth++
                    when (tag) {
                        "pPr" -> {
                            align = when (p.attr("algn")) {
                                "ctr" -> SlideAlign.CENTER
                                "r" -> SlideAlign.RIGHT
                                else -> SlideAlign.LEFT
                            }
                        }
                        "buChar" -> bullet = p.attr("char") ?: "•"
                        "buAutoNum" -> bullet = "•"
                        "buNone" -> bullet = null
                        "r" -> {
                            inRun = true
                            runSize = defaultPt; runBold = false; runItalic = false
                            runUnderline = false; runColor = 0xFF181C20.toInt()
                            runText.setLength(0)
                        }
                        "rPr" -> if (inRun) {
                            inRPr = true
                            p.attr("sz")?.toFloatOrNull()?.let { runSize = (it / 100f).coerceIn(6f, 96f) }
                            runBold = p.attr("b") == "1" || p.attr("b") == "true"
                            runItalic = p.attr("i") == "1" || p.attr("i") == "true"
                            runUnderline = p.attr("u").let { it != null && it != "none" }
                        }
                        "solidFill" -> if (inRPr) inSolid = true
                        "srgbClr", "schemeClr" -> if (inRPr && inSolid) {
                            resolvePptxColor(p, theme)?.let { runColor = it }
                        }
                        "t" -> if (inRun) inT = true
                        "br" -> if (inRun) runText.append('\n')
                    }
                }
                XmlPullParser.TEXT -> if (inT) runText.append(p.text.orEmpty())
                XmlPullParser.END_TAG -> {
                    when (p.localTag()) {
                        "t" -> inT = false
                        "solidFill" -> inSolid = false
                        "rPr" -> inRPr = false
                        "r" -> if (inRun) {
                            inRun = false
                            if (runText.isNotEmpty()) {
                                runs.add(SlideRun(runText.toString(), runSize, runColor, runBold, runItalic, runUnderline))
                            }
                        }
                    }
                    depth--
                }
            }
        }
        return SlideParagraph(runs, align, bullet)
    }

    private fun parsePicture(
        p: XmlPullParser,
        zip: OoxmlZip,
        rels: Map<String, OoxmlRel>,
        mediaCache: MutableMap<String, String>,
        tempCache: TempCache
    ): SlideElement.Image? {
        var rId: String? = null
        var x = 0f; var y = 0f; var w = 0f; var h = 0f
        var depth = 1
        while (depth > 0) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> {
                    depth++
                    when (p.localTag()) {
                        "blip" -> rId = p.attr("embed") ?: rId
                        "off" -> {
                            x = (p.attr("x")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                            y = (p.attr("y")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                        }
                        "ext" -> {
                            w = (p.attr("cx")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                            h = (p.attr("cy")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                        }
                    }
                }
                XmlPullParser.END_TAG -> depth--
            }
        }
        if (rId == null || w <= 0f || h <= 0f) return null
        val fileName = loadMedia(rId, zip, rels, mediaCache, tempCache) ?: return null
        return SlideElement.Image(x, y, w, h, fileName)
    }

    private fun parseTableFrame(p: XmlPullParser, theme: Map<String, Int>): SlideElement.Table? {
        var x = 0f; var y = 0f; var w = 0f; var h = 0f
        val colWidths = ArrayList<Float>()
        val rowHeights = ArrayList<Float>()
        val rows = ArrayList<List<SlideTableCell>>()
        var curRow: MutableList<SlideTableCell>? = null
        var curCellParas: MutableList<SlideParagraph>? = null
        var curFill = 0
        var curRowSpan = 1
        var curColSpan = 1
        var curCovered = false
        var inTcPr = false
        var inSolid = false
        var depth = 1

        while (depth > 0) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> {
                    val tag = p.localTag()
                    depth++
                    when (tag) {
                        "off" -> if (curRow == null) {
                            x = (p.attr("x")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                            y = (p.attr("y")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                        }
                        "ext" -> if (curRow == null && w == 0f) {
                            w = (p.attr("cx")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                            h = (p.attr("cy")?.toFloatOrNull() ?: 0f) / EMU_PER_PT
                        }
                        "gridCol" -> p.attr("w")?.toFloatOrNull()?.let { colWidths.add(it / EMU_PER_PT) }
                        "tr" -> {
                            rowHeights.add((p.attr("h")?.toFloatOrNull() ?: (28f * EMU_PER_PT)) / EMU_PER_PT)
                            curRow = ArrayList()
                        }
                        "tc" -> {
                            curCellParas = ArrayList()
                            curFill = 0
                            curRowSpan = p.attr("rowSpan")?.toIntOrNull() ?: 1
                            curColSpan = p.attr("gridSpan")?.toIntOrNull() ?: 1
                            curCovered = p.attr("hMerge") == "1" || p.attr("vMerge") == "1"
                        }
                        "tcPr" -> inTcPr = true
                        "solidFill" -> if (inTcPr) inSolid = true
                        "srgbClr", "schemeClr" -> if (inTcPr && inSolid) {
                            resolvePptxColor(p, theme)?.let { curFill = it }
                        }
                        "p" -> if (curCellParas != null) {
                            curCellParas.add(parseParagraph(p, theme, 12f))
                            depth-- // consumed
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (p.localTag()) {
                        "solidFill" -> inSolid = false
                        "tcPr" -> inTcPr = false
                        "tc" -> {
                            if (curRow != null && curCellParas != null) {
                                curRow.add(SlideTableCell(curCellParas, curFill, rowSpan = curRowSpan, colSpan = curColSpan, covered = curCovered))
                            }
                            curCellParas = null
                        }
                        "tr" -> {
                            if (curRow != null) rows.add(curRow)
                            curRow = null
                        }
                    }
                    depth--
                }
            }
        }
        if (rows.isEmpty() || w <= 0f || h <= 0f) return null
        return SlideElement.Table(x, y, w, h, colWidths, rowHeights, rows)
    }

    private fun loadMedia(
        rId: String,
        zip: OoxmlZip,
        rels: Map<String, OoxmlRel>,
        mediaCache: MutableMap<String, String>,
        tempCache: TempCache
    ): String? {
        val rel = rels[rId] ?: return null
        if (rel.external) return null
        mediaCache[rel.target]?.let { return it }
        val bytes = runCatching { zip.readBytes(rel.target, Limits.MAX_IMAGE_BYTES.toLong()) }.getOrNull() ?: return null
        if (bytes.isEmpty()) return null
        val ext = imageExtFromNameOrBytes(rel.target, bytes)
        if (ext !in setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")) return null
        val saved = tempCache.saveMedia(bytes, ext)
        mediaCache[rel.target] = saved
        return saved
    }

    private fun resolvePptxColor(p: XmlPullParser, theme: Map<String, Int>): Int? {
        val tag = p.localTag()
        return when (tag) {
            "srgbClr" -> ColorUtil.parseHex(p.attr("val"))
            "schemeClr" -> theme[p.attr("val")]
            else -> null
        }
    }
}
