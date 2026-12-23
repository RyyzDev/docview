package com.ryyz.docview.ui.sheet

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.OverScroller
import androidx.core.content.ContextCompat
import com.ryyz.docview.R
import com.ryyz.docview.model.CellAlign
import com.ryyz.docview.model.CellData
import com.ryyz.docview.model.CellVAlign
import com.ryyz.docview.model.MergedRange
import com.ryyz.docview.model.SheetModel
import com.ryyz.docview.model.WorkbookModel
import com.ryyz.docview.parser.ExcelFormatUtil
import kotlin.math.max
import kotlin.math.min

class SheetGridView(
    context: Context,
    private val workbook: WorkbookModel,
    private val onCellSelected: (ref: String, cell: CellData?) -> Unit
) : View(context) {

    private val density = resources.displayMetrics.density
    private val scaledDensity = resources.displayMetrics.scaledDensity

    private var sheetIndex = 0
    private var sheet: SheetModel = workbook.sheets.first()

    private val defaultColW = 92f * density
    private val defaultRowH = 28f * density
    private val rowHeaderW = 46f * density
    private val colHeaderH = 28f * density

    private var colPositions = FloatArray(0)
    private var rowPositions = FloatArray(0)
    private var mergeLookup = HashMap<Long, MergedRange>()
    private var coveredCells = HashSet<Long>()

    private var scale = 1f
    private var scrollXPos = 0f
    private var scrollYPos = 0f

    private var selectedRow = -1
    private var selectedCol = -1
    private var highlightedRow = -1
    private var highlightedCol = -1

    private val scroller = OverScroller(context)
    private val bgPaint = Paint()
    private val gridPaint = Paint().apply { strokeWidth = 1f }
    private val headerBgPaint = Paint()
    private val headerTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 11.5f * scaledDensity
    }
    private val cellBgPaint = Paint()
    private val cellBorderPaint = Paint().apply { strokeWidth = 1.4f * density }
    private val cellTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val selectStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }
    private val selectFillPaint = Paint().apply { style = Paint.Style.FILL }
    private val matchFillPaint = Paint().apply {
        style = Paint.Style.FILL
        color = 0x55FFCC00
    }
    private val defaultCellBg: Int
    private val defaultTextColor: Int
    private val tmpRect = RectF()

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val prev = scale
            scale = (scale * detector.scaleFactor).coerceIn(0.45f, 3.0f)
            val ratio = scale / prev
            val focusX = (detector.focusX - rowHeaderW).coerceAtLeast(0f)
            val focusY = (detector.focusY - colHeaderH).coerceAtLeast(0f)
            scrollXPos = (scrollXPos + focusX) * ratio - focusX
            scrollYPos = (scrollYPos + focusY) * ratio - focusY
            clampScroll()
            invalidate()
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            scroller.forceFinished(true)
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            scrollXPos += dx
            scrollYPos += dy
            clampScroll()
            invalidate()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            val maxScrollX = maxScrollX()
            val maxScrollY = maxScrollY()
            scroller.fling(
                scrollXPos.toInt(), scrollYPos.toInt(),
                (-vx).toInt(), (-vy).toInt(),
                0, maxScrollX.toInt(),
                0, maxScrollY.toInt()
            )
            postInvalidateOnAnimation()
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (e.x < rowHeaderW || e.y < colHeaderH) return false
            val docX = (e.x - rowHeaderW + scrollXPos) / scale
            val docY = (e.y - colHeaderH + scrollYPos) / scale
            val c = findIndex(colPositions, docX)
            val r = findIndex(rowPositions, docY)
            if (r in 0 until sheet.rowCount && c in 0 until sheet.colCount) {
                val merge = sheet.mergedRanges.firstOrNull {
                    r in it.firstRow..it.lastRow && c in it.firstCol..it.lastCol
                }
                selectedRow = merge?.firstRow ?: r
                selectedCol = merge?.firstCol ?: c
                val ref = ExcelFormatUtil.colIndexToName(selectedCol) + (selectedRow + 1)
                onCellSelected(ref, sheet.rows[selectedRow]?.get(selectedCol))
                invalidate()
                return true
            }
            return false
        }
    })

    init {
        defaultCellBg = ContextCompat.getColor(context, R.color.dv_surface)
        defaultTextColor = ContextCompat.getColor(context, R.color.dv_on_surface)
        bgPaint.color = defaultCellBg
        gridPaint.color = ContextCompat.getColor(context, R.color.dv_grid_line)
        headerBgPaint.color = ContextCompat.getColor(context, R.color.dv_header_bg)
        headerTextPaint.color = ContextCompat.getColor(context, R.color.dv_header_text)
        cellBorderPaint.color = defaultTextColor
        selectStrokePaint.color = ContextCompat.getColor(context, R.color.dv_selection_stroke)
        selectFillPaint.color = ContextCompat.getColor(context, R.color.dv_selection_fill)
        setSheet(0)
    }

    fun setSheet(index: Int) {
        sheetIndex = index.coerceIn(0, workbook.sheets.lastIndex)
        sheet = workbook.sheets[sheetIndex]
        buildGeometry()
        scrollXPos = 0f
        scrollYPos = 0f
        selectedRow = -1
        selectedCol = -1
        highlightedRow = -1
        highlightedCol = -1
        clampScroll()
        invalidate()
    }

    fun currentSheet(): SheetModel = sheet
    fun currentSheetIndex(): Int = sheetIndex

    fun focusCell(row: Int, col: Int, asSearchMatch: Boolean) {
        val r = row.coerceIn(0, sheet.rowCount - 1)
        val c = col.coerceIn(0, sheet.colCount - 1)
        selectedRow = r
        selectedCol = c
        if (asSearchMatch) {
            highlightedRow = r
            highlightedCol = c
        }
        val targetX = colPositions[c] * scale - (width - rowHeaderW) * 0.25f
        val targetY = rowPositions[r] * scale - (height - colHeaderH) * 0.25f
        scrollXPos = targetX
        scrollYPos = targetY
        clampScroll()
        val ref = ExcelFormatUtil.colIndexToName(c) + (r + 1)
        onCellSelected(ref, sheet.rows[r]?.get(c))
        invalidate()
    }

    private fun buildGeometry() {
        val cols = FloatArray(sheet.colCount + 1)
        for (c in 0 until sheet.colCount) {
            cols[c + 1] = cols[c] + (sheet.colWidthsPx[c]?.let { it * density * 0.72f } ?: defaultColW)
        }
        colPositions = cols

        val rows = FloatArray(sheet.rowCount + 1)
        for (r in 0 until sheet.rowCount) {
            rows[r + 1] = rows[r] + (sheet.rowHeightsPx[r]?.let { it * density * 0.72f } ?: defaultRowH)
        }
        rowPositions = rows

        mergeLookup.clear()
        coveredCells.clear()
        for (m in sheet.mergedRanges) {
            if (m.firstRow >= sheet.rowCount || m.firstCol >= sheet.colCount) continue
            mergeLookup[pack(m.firstRow, m.firstCol)] = m
            val lastR = m.lastRow.coerceAtMost(sheet.rowCount - 1)
            val lastC = m.lastCol.coerceAtMost(sheet.colCount - 1)
            for (r in m.firstRow..lastR) {
                for (c in m.firstCol..lastC) {
                    if (r != m.firstRow || c != m.firstCol) coveredCells.add(pack(r, c))
                }
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        var handled = scaleDetector.onTouchEvent(event)
        if (!scaleDetector.isInProgress) {
            handled = gestureDetector.onTouchEvent(event) || handled
        }
        return handled || super.onTouchEvent(event)
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollXPos = scroller.currX.toFloat()
            scrollYPos = scroller.currY.toFloat()
            clampScroll()
            postInvalidateOnAnimation()
        }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
        if (colPositions.size < 2 || rowPositions.size < 2) return

        val docLeft = scrollXPos / scale
        val docTop = scrollYPos / scale
        val docRight = (scrollXPos + (width - rowHeaderW)) / scale
        val docBottom = (scrollYPos + (height - colHeaderH)) / scale

        val firstCol = findIndex(colPositions, docLeft).coerceAtLeast(0)
        val lastCol = findIndex(colPositions, docRight).coerceIn(0, sheet.colCount - 1)
        val firstRow = findIndex(rowPositions, docTop).coerceAtLeast(0)
        val lastRow = findIndex(rowPositions, docBottom).coerceIn(0, sheet.rowCount - 1)

        // Draw cells area clipped outside headers
        canvas.save()
        canvas.clipRect(rowHeaderW, colHeaderH, width.toFloat(), height.toFloat())
        canvas.translate(rowHeaderW - scrollXPos, colHeaderH - scrollYPos)
        canvas.scale(scale, scale)

        // Subtle grid lines
        for (c in firstCol..lastCol + 1) {
            val x = colPositions[c]
            canvas.drawLine(x, rowPositions[firstRow], x, rowPositions[lastRow + 1], gridPaint)
        }
        for (r in firstRow..lastRow + 1) {
            val y = rowPositions[r]
            canvas.drawLine(colPositions[firstCol], y, colPositions[lastCol + 1], y, gridPaint)
        }

        // Draw visible cells + any merge whose anchor starts above/left of viewport
        val drawSet = HashSet<Long>()
        for (r in firstRow..lastRow) {
            val rowMap = sheet.rows[r]
            for (c in firstCol..lastCol) {
                val key = pack(r, c)
                if (coveredCells.contains(key)) continue
                drawSet.add(key)
                drawCell(canvas, r, c, rowMap?.get(c), mergeLookup[key])
            }
        }
        // Check merges overlapping viewport whose anchor is outside
        for (m in sheet.mergedRanges) {
            if (m.lastRow >= firstRow && m.firstRow <= lastRow && m.lastCol >= firstCol && m.firstCol <= lastCol) {
                val key = pack(m.firstRow, m.firstCol)
                if (drawSet.add(key)) {
                    drawCell(canvas, m.firstRow, m.firstCol, sheet.rows[m.firstRow]?.get(m.firstCol), m)
                }
            }
        }

        // Search highlight & active selection box
        if (highlightedRow in 0 until sheet.rowCount && highlightedCol in 0 until sheet.colCount) {
            computeCellRect(highlightedRow, highlightedCol, mergeLookup[pack(highlightedRow, highlightedCol)], tmpRect)
            canvas.drawRect(tmpRect, matchFillPaint)
        }
        if (selectedRow in 0 until sheet.rowCount && selectedCol in 0 until sheet.colCount) {
            computeCellRect(selectedRow, selectedCol, mergeLookup[pack(selectedRow, selectedCol)], tmpRect)
            canvas.drawRect(tmpRect, selectFillPaint)
            canvas.drawRect(tmpRect, selectStrokePaint)
        }
        canvas.restore()

        // Frozen column headers
        canvas.save()
        canvas.clipRect(rowHeaderW, 0f, width.toFloat(), colHeaderH)
        canvas.drawRect(rowHeaderW, 0f, width.toFloat(), colHeaderH, headerBgPaint)
        for (c in firstCol..lastCol) {
            val left = rowHeaderW + colPositions[c] * scale - scrollXPos
            val right = rowHeaderW + colPositions[c + 1] * scale - scrollXPos
            canvas.drawLine(right, 0f, right, colHeaderH, gridPaint)
            val cx = (left + right) * 0.5f
            val cy = colHeaderH * 0.5f - (headerTextPaint.descent() + headerTextPaint.ascent()) * 0.5f
            canvas.drawText(ExcelFormatUtil.colIndexToName(c), cx, cy, headerTextPaint)
        }
        canvas.restore()

        // Frozen row headers
        canvas.save()
        canvas.clipRect(0f, colHeaderH, rowHeaderW, height.toFloat())
        canvas.drawRect(0f, colHeaderH, rowHeaderW, height.toFloat(), headerBgPaint)
        for (r in firstRow..lastRow) {
            val top = colHeaderH + rowPositions[r] * scale - scrollYPos
            val bottom = colHeaderH + rowPositions[r + 1] * scale - scrollYPos
            canvas.drawLine(0f, bottom, rowHeaderW, bottom, gridPaint)
            val cy = (top + bottom) * 0.5f - (headerTextPaint.descent() + headerTextPaint.ascent()) * 0.5f
            canvas.drawText((r + 1).toString(), rowHeaderW * 0.5f, cy, headerTextPaint)
        }
        canvas.restore()

        // Top-left corner cap
        canvas.drawRect(0f, 0f, rowHeaderW, colHeaderH, headerBgPaint)
        canvas.drawLine(rowHeaderW, 0f, rowHeaderW, height.toFloat(), gridPaint)
        canvas.drawLine(0f, colHeaderH, width.toFloat(), colHeaderH, gridPaint)
    }

    private fun drawCell(canvas: Canvas, r: Int, c: Int, cell: CellData?, merge: MergedRange?) {
        computeCellRect(r, c, merge, tmpRect)
        val style = if (cell != null) workbook.styleAt(cell.styleIndex) else null

        if (style != null && style.bgColor != 0) {
            cellBgPaint.color = style.bgColor
            canvas.drawRect(tmpRect, cellBgPaint)
        }

        if (style != null) {
            if (style.borderTop) canvas.drawLine(tmpRect.left, tmpRect.top, tmpRect.right, tmpRect.top, cellBorderPaint)
            if (style.borderRight) canvas.drawLine(tmpRect.right, tmpRect.top, tmpRect.right, tmpRect.bottom, cellBorderPaint)
            if (style.borderBottom) canvas.drawLine(tmpRect.left, tmpRect.bottom, tmpRect.right, tmpRect.bottom, cellBorderPaint)
            if (style.borderLeft) canvas.drawLine(tmpRect.left, tmpRect.top, tmpRect.left, tmpRect.bottom, cellBorderPaint)
        }

        val text = cell?.displayText.orEmpty()
        if (text.isEmpty() || style == null) return

        val pad = 5f * density
        val availW = (tmpRect.width() - pad * 2f).coerceAtLeast(1f)
        val bgIsCustom = style.bgColor != 0
        cellTextPaint.color = if (!bgIsCustom && isDefaultDarkColor(style.textColor)) {
            defaultTextColor
        } else {
            style.textColor
        }
        cellTextPaint.textSize = style.fontSizeSp * scaledDensity * 0.92f
        cellTextPaint.isUnderlineText = style.underline
        val tfStyle = when {
            style.bold && style.italic -> Typeface.BOLD_ITALIC
            style.bold -> Typeface.BOLD
            style.italic -> Typeface.ITALIC
            else -> Typeface.NORMAL
        }
        cellTextPaint.typeface = Typeface.create(Typeface.DEFAULT, tfStyle)

        val align = when {
            style.align == CellAlign.CENTER -> Layout.Alignment.ALIGN_CENTER
            style.align == CellAlign.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
            cell?.isNumeric == true && style.align == CellAlign.LEFT -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_NORMAL
        }

        canvas.save()
        canvas.clipRect(tmpRect.left + 1f, tmpRect.top + 1f, tmpRect.right - 1f, tmpRect.bottom - 1f)
        if (style.wrapText || text.contains('\n')) {
            val sl = StaticLayout.Builder.obtain(text, 0, text.length, cellTextPaint, availW.toInt())
                .setAlignment(align)
                .setIncludePad(false)
                .build()
            val ty = when (style.vAlign) {
                CellVAlign.TOP -> tmpRect.top + pad * 0.5f
                CellVAlign.BOTTOM -> tmpRect.bottom - pad * 0.5f - sl.height
                CellVAlign.MIDDLE -> tmpRect.centerY() - sl.height * 0.5f
            }
            canvas.translate(tmpRect.left + pad, ty)
            sl.draw(canvas)
        } else {
            val measured = cellTextPaint.measureText(text)
            val tx = when (align) {
                Layout.Alignment.ALIGN_CENTER -> tmpRect.centerX() - measured * 0.5f
                Layout.Alignment.ALIGN_OPPOSITE -> tmpRect.right - pad - measured
                else -> tmpRect.left + pad
            }
            val ty = when (style.vAlign) {
                CellVAlign.TOP -> tmpRect.top + pad * 0.5f - cellTextPaint.ascent()
                CellVAlign.BOTTOM -> tmpRect.bottom - pad * 0.5f - cellTextPaint.descent()
                CellVAlign.MIDDLE -> tmpRect.centerY() - (cellTextPaint.descent() + cellTextPaint.ascent()) * 0.5f
            }
            canvas.drawText(text, tx, ty, cellTextPaint)
        }
        canvas.restore()
    }

    private fun isDefaultDarkColor(c: Int): Boolean {
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        return r < 40 && g < 40 && b < 40
    }

    private fun computeCellRect(r: Int, c: Int, merge: MergedRange?, out: RectF) {
        val lastR = (merge?.lastRow ?: r).coerceAtMost(sheet.rowCount - 1)
        val lastC = (merge?.lastCol ?: c).coerceAtMost(sheet.colCount - 1)
        out.set(colPositions[c], rowPositions[r], colPositions[lastC + 1], rowPositions[lastR + 1])
    }

    private fun maxScrollX(): Float =
        max(0f, (colPositions.lastOrNull() ?: 0f) * scale - (width - rowHeaderW) + 40f)

    private fun maxScrollY(): Float =
        max(0f, (rowPositions.lastOrNull() ?: 0f) * scale - (height - colHeaderH) + 40f)

    private fun clampScroll() {
        scrollXPos = scrollXPos.coerceIn(0f, maxScrollX())
        scrollYPos = scrollYPos.coerceIn(0f, maxScrollY())
    }

    private fun findIndex(positions: FloatArray, value: Float): Int {
        var lo = 0
        var hi = positions.size - 2
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            when {
                value < positions[mid] -> hi = mid - 1
                value >= positions[mid + 1] -> lo = mid + 1
                else -> return mid
            }
        }
        return min(max(0, lo), (positions.size - 2).coerceAtLeast(0))
    }

    private fun pack(r: Int, c: Int): Long = (r.toLong() shl 32) or (c.toLong() and 0xFFFFFFFFL)
}
