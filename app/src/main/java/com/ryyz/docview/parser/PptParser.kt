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
import com.ryyz.docview.model.SlideVAlign
import org.apache.poi.ddf.EscherChildAnchorRecord
import org.apache.poi.ddf.EscherClientAnchorRecord
import org.apache.poi.ddf.EscherContainerRecord
import org.apache.poi.ddf.EscherOptRecord
import org.apache.poi.ddf.EscherPropertyTypes
import org.apache.poi.ddf.EscherSimpleProperty
import org.apache.poi.ddf.EscherSpRecord
import org.apache.poi.ddf.EscherSpgrRecord
import org.apache.poi.hslf.model.textproperties.TextProp
import org.apache.poi.hslf.model.textproperties.TextPropCollection
import org.apache.poi.sl.usermodel.TextShape
import org.apache.poi.hslf.record.ColorSchemeAtom
import org.apache.poi.hslf.record.Document
import org.apache.poi.hslf.record.DocumentAtom
import org.apache.poi.hslf.record.EscherTextboxWrapper
import org.apache.poi.hslf.record.PersistPtrHolder
import org.apache.poi.hslf.record.Slide
import org.apache.poi.hslf.record.SlideAtom
import org.apache.poi.hslf.record.StyleTextPropAtom
import org.apache.poi.hslf.record.TextBytesAtom
import org.apache.poi.hslf.record.TextCharsAtom
import org.apache.poi.hslf.record.TextHeaderAtom
import org.apache.poi.hslf.usermodel.HSLFPictureData
import org.apache.poi.hslf.usermodel.HSLFSlideShowImpl
import org.apache.poi.sl.usermodel.ShapeType
import java.io.File
import java.io.FileInputStream

/**
 * Pure record-level legacy .ppt reader using HSLFSlideShowImpl + Escher records.
 * Avoids HSLFSlideShow/HSLFSlide/HSLFShape completely so zero java.awt classes are touched on Android.
 */
object PptParser {
    // PowerPoint master coordinate space: 576 master units = 1 inch = 72 pt -> 8 master units per pt.
    private const val MASTER_PER_PT = 8f
    private const val EMU_PER_PT = 12700f

    fun parse(file: File, tempCache: TempCache): PresentationModel {
        FileInputStream(file).use { fis ->
            HSLFSlideShowImpl(fis).use { impl ->
                val records = impl.records
                val doc = records.filterIsInstance<Document>().firstOrNull()
                val docAtom: DocumentAtom? = doc?.documentAtom
                val widthPt = docAtom?.slideSizeX?.toFloat()?.takeIf { it > 0f }?.div(MASTER_PER_PT) ?: 720f
                val heightPt = docAtom?.slideSizeY?.toFloat()?.takeIf { it > 0f }?.div(MASTER_PER_PT) ?: 540f

                val pictures: List<HSLFPictureData> = runCatching { impl.pictureData }.getOrDefault(emptyList())
                val savedMediaByIndex = HashMap<Int, String>()

                val slideRecords = records.filterIsInstance<Slide>()
                val truncated = slideRecords.size > Limits.MAX_SLIDES
                val slides = ArrayList<SlideModel>()

                slideRecords.take(Limits.MAX_SLIDES).forEachIndexed { idx, slide ->
                    val scheme = slide.colorScheme
                    val bgColor = scheme?.let { bgrToArgb(it.backgroundColourRGB) } ?: 0xFFFFFFFF.toInt()
                    val elements = ArrayList<SlideElement>()
                    var titleText = ""

                    val ppDrawing = slide.ppDrawing
                    val dg = ppDrawing?.dgContainer
                    if (dg != null) {
                        val textByShapeId = HashMap<Int, EscherTextboxWrapper>()
                        ppDrawing.textboxWrappers?.forEach { w ->
                            textByShapeId[w.shapeId] = w
                        }
                        val spgr = dg.childContainers.firstOrNull { it.recordId == EscherContainerRecord.SPGR_CONTAINER }
                        if (spgr != null) {
                            walkContainer(
                                container = spgr,
                                textByShapeId = textByShapeId,
                                scheme = scheme,
                                pictures = pictures,
                                savedMedia = savedMediaByIndex,
                                tempCache = tempCache,
                                out = elements,
                                parentBounds = null,
                                parentGroupCoords = null,
                                onTitle = { if (titleText.isEmpty()) titleText = it }
                            )
                        }
                    }

                    slides.add(
                        SlideModel(
                            index = idx,
                            bgColor = bgColor,
                            elements = elements,
                            title = titleText
                        )
                    )
                }

                return PresentationModel(
                    widthPt = widthPt,
                    heightPt = heightPt,
                    slides = slides.ifEmpty { listOf(SlideModel(0, elements = emptyList())) },
                    truncated = truncated
                )
            }
        }
    }

    private data class RectPts(val x: Float, val y: Float, val w: Float, val h: Float)

    private fun walkContainer(
        container: EscherContainerRecord,
        textByShapeId: Map<Int, EscherTextboxWrapper>,
        scheme: ColorSchemeAtom?,
        pictures: List<HSLFPictureData>,
        savedMedia: MutableMap<Int, String>,
        tempCache: TempCache,
        out: MutableList<SlideElement>,
        parentBounds: RectPts?,
        parentGroupCoords: RectPts?,
        onTitle: (String) -> Unit
    ) {
        val children = container.childContainers
        for (child in children) {
            if (child.recordId == EscherContainerRecord.SPGR_CONTAINER) {
                val ownHeader = child.childContainers.firstOrNull { it.recordId == EscherContainerRecord.SP_CONTAINER }
                val spgrRec = ownHeader?.getChildById<EscherSpgrRecord>(EscherSpgrRecord.RECORD_ID)
                val groupBounds = ownHeader?.let { extractAnchor(it, parentBounds, parentGroupCoords) }
                val groupCoords = spgrRec?.let {
                    RectPts(
                        it.rectX1.toFloat(),
                        it.rectY1.toFloat(),
                        (it.rectX2 - it.rectX1).toFloat(),
                        (it.rectY2 - it.rectY1).toFloat()
                    )
                }
                walkContainer(child, textByShapeId, scheme, pictures, savedMedia, tempCache, out, groupBounds, groupCoords, onTitle)
            } else if (child.recordId == EscherContainerRecord.SP_CONTAINER) {
                val sp = child.getChildById<EscherSpRecord>(EscherSpRecord.RECORD_ID) ?: continue
                if ((sp.flags and EscherSpRecord.FLAG_GROUP) != 0) continue
                if ((sp.flags and EscherSpRecord.FLAG_BACKGROUND) != 0) continue

                val rect = extractAnchor(child, parentBounds, parentGroupCoords) ?: continue
                if (rect.w <= 0f && rect.h <= 0f) continue

                val opt = child.getChildById<EscherOptRecord>(EscherOptRecord.RECORD_ID)
                val blipIdx = getOptInt(opt, EscherPropertyTypes.BLIP__BLIPTODISPLAY)
                if (blipIdx != null && blipIdx > 0 && blipIdx <= pictures.size && rect.w > 0f && rect.h > 0f) {
                    val mediaName = savePictureOnce(blipIdx - 1, pictures, savedMedia, tempCache)
                    if (mediaName != null) {
                        out.add(SlideElement.Image(rect.x, rect.y, rect.w, rect.h, mediaName))
                        continue
                    }
                }

                val kind = mapShapeKind(sp.shapeType)
                val fill = extractFillColor(opt, scheme)
                val (stroke, strokePt) = extractLine(opt, scheme)
                val tbWrapper = textByShapeId[sp.shapeId]
                val (paragraphs, isTitle) = if (tbWrapper != null) {
                    extractParagraphs(tbWrapper, scheme)
                } else Pair(emptyList(), false)

                if (paragraphs.isEmpty() && fill == 0 && stroke == 0) continue
                if (isTitle) {
                    val t = paragraphs.joinToString(" ") { p -> p.runs.joinToString("") { it.text } }.trim()
                    if (t.isNotEmpty()) onTitle(t)
                }

                out.add(
                    SlideElement.Shape(
                        x = rect.x, y = rect.y, w = rect.w, h = rect.h,
                        kind = kind,
                        fillColor = fill,
                        strokeColor = stroke,
                        strokeWidthPt = strokePt,
                        paragraphs = paragraphs,
                        vAlign = SlideVAlign.TOP
                    )
                )
            }
        }
    }

    private fun extractAnchor(
        spContainer: EscherContainerRecord,
        parentBounds: RectPts?,
        parentGroupCoords: RectPts?
    ): RectPts? {
        val childAnchor = spContainer.getChildById<EscherChildAnchorRecord>(EscherChildAnchorRecord.RECORD_ID)
        if (childAnchor != null && parentBounds != null && parentGroupCoords != null && parentGroupCoords.w > 0f && parentGroupCoords.h > 0f) {
            val sx = parentBounds.w / parentGroupCoords.w
            val sy = parentBounds.h / parentGroupCoords.h
            return RectPts(
                x = parentBounds.x + (childAnchor.dx1 - parentGroupCoords.x) * sx,
                y = parentBounds.y + (childAnchor.dy1 - parentGroupCoords.y) * sy,
                w = (childAnchor.dx2 - childAnchor.dx1) * sx,
                h = (childAnchor.dy2 - childAnchor.dy1) * sy
            )
        }
        val ca = spContainer.getChildById<EscherClientAnchorRecord>(EscherClientAnchorRecord.RECORD_ID) ?: return null
        // PowerPoint short ClientAnchor: flag=top, col1=left, dx1=right, row1=bottom (master units = 1/8 pt)
        val top = (ca.flag.toInt() and 0xFFFF) / MASTER_PER_PT
        val left = (ca.col1.toInt() and 0xFFFF) / MASTER_PER_PT
        val right = (ca.dx1.toInt() and 0xFFFF) / MASTER_PER_PT
        val bottom = (ca.row1.toInt() and 0xFFFF) / MASTER_PER_PT
        if (right < left || bottom < top) return null
        return RectPts(left, top, right - left, bottom - top)
    }

    private fun extractParagraphs(
        wrapper: EscherTextboxWrapper,
        scheme: ColorSchemeAtom?
    ): Pair<List<SlideParagraph>, Boolean> {
        val kids = wrapper.childRecords ?: return Pair(emptyList(), false)
        var rawText = ""
        var styleAtom: StyleTextPropAtom? = null
        var isTitle = false
        for (rec in kids) {
            when (rec) {
                is TextHeaderAtom -> {
                    val tp = rec.textTypeEnum
                    if (tp == TextShape.TextPlaceholder.TITLE || tp == TextShape.TextPlaceholder.CENTER_TITLE) {
                        isTitle = true
                    }
                }
                is TextCharsAtom -> if (rawText.isEmpty()) rawText = rec.text.orEmpty()
                is TextBytesAtom -> if (rawText.isEmpty()) rawText = rec.text.orEmpty()
                is StyleTextPropAtom -> styleAtom = rec
            }
        }
        if (rawText.isEmpty()) return Pair(emptyList(), isTitle)
        val normalized = rawText.replace("\r\n", "\n").replace('\r', '\n')

        val defaultSize = if (isTitle) 28f else 16f
        val defaultColor = scheme?.let { bgrToArgb(it.textAndLinesColourRGB) } ?: 0xFF181C20.toInt()

        val charStyles: List<TextPropCollection> = styleAtom?.characterStyles.orEmpty()
        val paraStyles: List<TextPropCollection> = styleAtom?.paragraphStyles.orEmpty()

        // Split paragraphs while tracking style spans across character offset
        val paragraphs = ArrayList<SlideParagraph>()
        val lines = normalized.split('\n')
        var offset = 0
        var pStyleIdx = 0
        var pCovered = 0
        for (line in lines) {
            val lineLen = line.length
            val ps = paraStyles.getOrNull(pStyleIdx)
            val alignVal = ps?.findByName<TextProp>("alignment")?.value ?: 0
            val align = when (alignVal) {
                1 -> SlideAlign.CENTER
                2 -> SlideAlign.RIGHT
                else -> SlideAlign.LEFT
            }
            val hasBullet = (ps?.findByName<TextProp>("bullet.flags")?.value ?: 0) and 1 != 0
            val bullet = if (hasBullet) "•" else null

            val runs = if (charStyles.isEmpty()) {
                if (line.isNotEmpty()) listOf(SlideRun(line, defaultSize, defaultColor)) else emptyList()
            } else {
                sliceCharRuns(normalized, offset, offset + lineLen, charStyles, defaultSize, defaultColor, scheme)
            }
            if (runs.isNotEmpty()) paragraphs.add(SlideParagraph(runs, align, bullet))

            offset += lineLen + 1
            if (ps != null) {
                pCovered += lineLen + 1
                if (pCovered >= ps.charactersCovered) {
                    pCovered = 0
                    pStyleIdx++
                }
            }
        }
        return Pair(paragraphs, isTitle)
    }

    private fun sliceCharRuns(
        text: String,
        start: Int,
        end: Int,
        charStyles: List<TextPropCollection>,
        defaultSize: Float,
        defaultColor: Int,
        scheme: ColorSchemeAtom?
    ): List<SlideRun> {
        val runs = ArrayList<SlideRun>()
        var csStart = 0
        for (cs in charStyles) {
            val csEnd = csStart + cs.charactersCovered
            val overlapStart = maxOf(start, csStart)
            val overlapEnd = minOf(end, csEnd)
            if (overlapEnd > overlapStart && overlapEnd <= text.length) {
                val flags = cs.findByName<TextProp>("char_flags")?.value ?: 0
                val bold = (flags and 0x01) != 0
                val italic = (flags and 0x02) != 0
                val underline = (flags and 0x04) != 0
                val fontSize = cs.findByName<TextProp>("font.size")?.value?.toFloat()?.takeIf { it > 0f } ?: defaultSize
                val rawCol = cs.findByName<TextProp>("font.color")?.value
                val color = resolveEscherColor(rawCol, scheme) ?: defaultColor
                runs.add(
                    SlideRun(
                        text = text.substring(overlapStart, overlapEnd),
                        fontSizePt = fontSize.coerceIn(6f, 96f),
                        color = color,
                        bold = bold,
                        italic = italic,
                        underline = underline
                    )
                )
            }
            csStart = csEnd
            if (csStart >= end) break
        }
        if (runs.isEmpty() && end > start && end <= text.length) {
            runs.add(SlideRun(text.substring(start, end), defaultSize, defaultColor))
        }
        return runs
    }

    private fun savePictureOnce(
        index: Int,
        pictures: List<HSLFPictureData>,
        saved: MutableMap<Int, String>,
        tempCache: TempCache
    ): String? {
        saved[index]?.let { return it }
        val pic = pictures.getOrNull(index) ?: return null
        val bytes = runCatching { pic.data }.getOrNull() ?: return null
        if (bytes.isEmpty() || bytes.size > Limits.MAX_IMAGE_BYTES) return null
        val ext = imageExtFromNameOrBytes(pic.type?.extension, bytes)
        if (ext !in setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")) return null
        val name = tempCache.saveMedia(bytes, ext)
        saved[index] = name
        return name
    }

    private fun extractFillColor(opt: EscherOptRecord?, scheme: ColorSchemeAtom?): Int {
        val noFill = getOptInt(opt, EscherPropertyTypes.FILL__NOFILLHITTEST) ?: 0
        val hasFill = (noFill and 0x10) != 0 && (noFill and 0x00100000) == 0
        if (!hasFill && noFill != 0) return 0
        val raw = getOptInt(opt, EscherPropertyTypes.FILL__FILLCOLOR) ?: return 0
        if (!hasFill) return 0
        return resolveEscherColor(raw, scheme) ?: 0
    }

    private fun extractLine(opt: EscherOptRecord?, scheme: ColorSchemeAtom?): Pair<Int, Float> {
        val flags = getOptInt(opt, EscherPropertyTypes.LINESTYLE__NOLINEDRAWDASH) ?: 0
        val hasLine = (flags and 0x08) != 0 && (flags and 0x00080000) == 0
        if (!hasLine) return Pair(0, 1f)
        val col = resolveEscherColor(getOptInt(opt, EscherPropertyTypes.LINESTYLE__COLOR), scheme) ?: 0xFF333333.toInt()
        val widthEmu = getOptInt(opt, EscherPropertyTypes.LINESTYLE__LINEWIDTH) ?: 12700
        return Pair(col, (widthEmu / EMU_PER_PT).coerceIn(0.5f, 8f))
    }

    private fun getOptInt(opt: EscherOptRecord?, type: EscherPropertyTypes): Int? {
        val prop = opt?.lookup<EscherSimpleProperty>(type) ?: return null
        return prop.propertyValue
    }

    private fun resolveEscherColor(raw: Int?, scheme: ColorSchemeAtom?): Int? {
        if (raw == null) return null
        if ((raw and 0x08000000) != 0 && scheme != null) {
            val idx = raw and 0xFF
            if (idx !in 0..7) return null
            return bgrToArgb(scheme.getColor(idx))
        }
        return bgrToArgb(raw)
    }

    private fun bgrToArgb(bgr: Int): Int {
        val r = bgr and 0xFF
        val g = (bgr shr 8) and 0xFF
        val b = (bgr shr 16) and 0xFF
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun mapShapeKind(shapeType: Short): SlideShapeKind = when (ShapeType.forId(shapeType.toInt(), false)) {
        ShapeType.ROUND_RECT -> SlideShapeKind.ROUND_RECT
        ShapeType.ELLIPSE -> SlideShapeKind.ELLIPSE
        ShapeType.LINE -> SlideShapeKind.LINE
        else -> SlideShapeKind.RECT
    }
}
