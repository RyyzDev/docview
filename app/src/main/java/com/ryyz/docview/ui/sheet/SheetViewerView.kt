package com.ryyz.docview.ui.sheet

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.pdf.PrintedPdfDocument
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.ryyz.docview.R
import com.ryyz.docview.model.WorkbookModel
import com.ryyz.docview.parser.ExcelFormatUtil
import java.io.FileOutputStream

@SuppressLint("ViewConstructor")
class SheetViewerView(
    context: Context,
    private val workbook: WorkbookModel,
    private val onSearchCount: (active: Int, total: Int) -> Unit
) : LinearLayout(context) {

    private val density = resources.displayMetrics.density
    private val cellRefView: TextView
    private val cellValueView: TextView
    private val copyBtn: TextView
    private val gridView: SheetGridView
    private val tabStrip: LinearLayout
    private val tabViews = ArrayList<TextView>()

    private data class Match(val sheetIdx: Int, val row: Int, val col: Int)
    private var matches: List<Match> = emptyList()
    private var matchCursor = -1
    private var currentValueToCopy = ""

    init {
        orientation = VERTICAL
        setBackgroundColor(ContextCompat.getColor(context, R.color.dv_bg))

        // Formula / full-value inspection bar
        val formulaBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(ContextCompat.getColor(context, R.color.dv_surface))
            setPadding((10 * density).toInt(), (6 * density).toInt(), (10 * density).toInt(), (6 * density).toInt())
        }
        cellRefView = TextView(context).apply {
            text = "A1"
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(ContextCompat.getColor(context, R.color.dv_primary))
            setPadding(0, 0, (10 * density).toInt(), 0)
        }
        cellValueView = TextView(context).apply {
            text = ""
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(ContextCompat.getColor(context, R.color.dv_on_surface))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        copyBtn = TextView(context).apply {
            text = context.getString(R.string.copy)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.dv_primary))
            setPadding((10 * density).toInt(), (4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt())
            visibility = View.GONE
            setOnClickListener {
                if (currentValueToCopy.isNotEmpty()) {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("cell", currentValueToCopy))
                    Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show()
                }
            }
        }
        formulaBar.addView(cellRefView)
        formulaBar.addView(cellValueView)
        formulaBar.addView(copyBtn)
        addView(formulaBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        addDivider()

        gridView = SheetGridView(context, workbook) { ref, cell ->
            cellRefView.text = ref
            val valText = cell?.displayText.orEmpty()
            val formula = cell?.formula
            currentValueToCopy = valText.ifEmpty { formula.orEmpty() }
            cellValueView.text = when {
                formula != null && valText.isNotEmpty() -> "$valText  (=$formula)"
                formula != null -> "=$formula"
                else -> valText
            }
            copyBtn.visibility = if (currentValueToCopy.isNotEmpty()) View.VISIBLE else View.GONE
        }
        addView(gridView, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        addDivider()

        val tabScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(ContextCompat.getColor(context, R.color.dv_surface))
        }
        tabStrip = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((6 * density).toInt(), (4 * density).toInt(), (6 * density).toInt(), (4 * density).toInt())
        }
        workbook.sheets.forEachIndexed { idx, sh ->
            val tv = TextView(context).apply {
                text = sh.name
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding((14 * density).toInt(), (8 * density).toInt(), (14 * density).toInt(), (8 * density).toInt())
                setOnClickListener { selectTab(idx) }
            }
            tabViews.add(tv)
            tabStrip.addView(tv)
        }
        tabScroll.addView(tabStrip)
        addView(tabScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        updateTabHighlight(0)
    }

    private fun addDivider() {
        addView(View(context).apply {
            setBackgroundColor(ContextCompat.getColor(context, R.color.dv_divider))
        }, LayoutParams(LayoutParams.MATCH_PARENT, 1))
    }

    private fun selectTab(idx: Int) {
        gridView.setSheet(idx)
        updateTabHighlight(idx)
    }

    private fun updateTabHighlight(activeIdx: Int) {
        val primary = ContextCompat.getColor(context, R.color.dv_primary)
        val soft = ContextCompat.getColor(context, R.color.dv_accent_soft)
        val muted = ContextCompat.getColor(context, R.color.dv_on_surface_muted)
        tabViews.forEachIndexed { i, tv ->
            if (i == activeIdx) {
                tv.setTextColor(primary)
                tv.setBackgroundColor(soft)
                tv.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            } else {
                tv.setTextColor(muted)
                tv.setBackgroundColor(Color.TRANSPARENT)
                tv.setTypeface(Typeface.DEFAULT, Typeface.NORMAL)
            }
        }
    }

    fun search(query: String) {
        val q = query.trim()
        if (q.isEmpty()) {
            clearSearch()
            return
        }
        val found = ArrayList<Match>()
        workbook.sheets.forEachIndexed { si, sh ->
            sh.rows.entries.sortedBy { it.key }.forEach { (r, rowMap) ->
                rowMap.entries.sortedBy { it.key }.forEach { (c, cell) ->
                    if (cell.displayText.contains(q, ignoreCase = true) ||
                        cell.formula?.contains(q, ignoreCase = true) == true
                    ) {
                        found.add(Match(si, r, c))
                    }
                }
            }
        }
        matches = found
        if (matches.isEmpty()) {
            matchCursor = -1
            onSearchCount(0, 0)
        } else {
            matchCursor = 0
            jumpToMatch(0)
        }
    }

    fun nextMatch() {
        if (matches.isEmpty()) return
        matchCursor = (matchCursor + 1) % matches.size
        jumpToMatch(matchCursor)
    }

    fun prevMatch() {
        if (matches.isEmpty()) return
        matchCursor = if (matchCursor - 1 < 0) matches.lastIndex else matchCursor - 1
        jumpToMatch(matchCursor)
    }

    fun clearSearch() {
        matches = emptyList()
        matchCursor = -1
        onSearchCount(0, 0)
    }

    private fun jumpToMatch(idx: Int) {
        val m = matches[idx]
        if (gridView.currentSheetIndex() != m.sheetIdx) {
            gridView.setSheet(m.sheetIdx)
            updateTabHighlight(m.sheetIdx)
        }
        gridView.focusCell(m.row, m.col, asSearchMatch = true)
        onSearchCount(idx + 1, matches.size)
    }

    fun createPrintAdapter(docName: String): PrintDocumentAdapter {
        val sh = gridView.currentSheet()
        return object : PrintDocumentAdapter() {
            private var attrs: PrintAttributes? = null

            override fun onLayout(
                oldAttributes: PrintAttributes?,
                newAttributes: PrintAttributes,
                cancellationSignal: CancellationSignal?,
                callback: LayoutResultCallback,
                extras: Bundle?
            ) {
                if (cancellationSignal?.isCanceled == true) {
                    callback.onLayoutCancelled()
                    return
                }
                attrs = newAttributes
                val rowsPerPage = 35
                val pageCount = ((sh.rowCount + rowsPerPage - 1) / rowsPerPage).coerceAtLeast(1)
                callback.onLayoutFinished(
                    PrintDocumentInfo.Builder(docName)
                        .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                        .setPageCount(pageCount)
                        .build(),
                    true
                )
            }

            override fun onWrite(
                pages: Array<out PageRange>?,
                destination: ParcelFileDescriptor,
                cancellationSignal: CancellationSignal?,
                callback: WriteResultCallback
            ) {
                val a = attrs ?: return
                val pdf = PrintedPdfDocument(context, a)
                val rowsPerPage = 35
                val maxColsPrint = sh.colCount.coerceAtMost(12)
                val totalPages = ((sh.rowCount + rowsPerPage - 1) / rowsPerPage).coerceAtLeast(1)
                val linePaint = Paint().apply { color = Color.LTGRAY; strokeWidth = 0.6f }
                val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 8f }

                try {
                    for (p in 0 until totalPages) {
                        if (cancellationSignal?.isCanceled == true) {
                            callback.onWriteCancelled()
                            pdf.close()
                            return
                        }
                        val page = pdf.startPage(p)
                        val c = page.canvas
                        val margin = 24f
                        val cw = (page.info.pageWidth - margin * 2f) / maxColsPrint.coerceAtLeast(1)
                        val rh = ((page.info.pageHeight - margin * 2f) / (rowsPerPage + 1)).coerceAtMost(18f)
                        val startRow = p * rowsPerPage
                        val endRow = (startRow + rowsPerPage).coerceAtMost(sh.rowCount)

                        textPaint.typeface = Typeface.DEFAULT_BOLD
                        c.drawText("${sh.name} (baris ${startRow + 1}-$endRow)", margin, margin - 6f, textPaint)
                        textPaint.typeface = Typeface.DEFAULT

                        for (r in startRow until endRow) {
                            val y = margin + (r - startRow) * rh
                            val rowMap = sh.rows[r]
                            for (col in 0 until maxColsPrint) {
                                val x = margin + col * cw
                                c.drawRect(x, y, x + cw, y + rh, linePaint)
                                val txt = rowMap?.get(col)?.displayText.orEmpty().take(18)
                                if (txt.isNotEmpty()) c.drawText(txt, x + 2f, y + rh - 4f, textPaint)
                            }
                        }
                        pdf.finishPage(page)
                    }
                    FileOutputStream(destination.fileDescriptor).use { pdf.writeTo(it) }
                    callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                } catch (t: Throwable) {
                    callback.onWriteFailed(t.message)
                } finally {
                    pdf.close()
                }
            }
        }
    }
}
