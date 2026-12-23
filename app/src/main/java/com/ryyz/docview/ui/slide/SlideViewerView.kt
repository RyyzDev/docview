package com.ryyz.docview.ui.slide

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.pdf.PrintedPdfDocument
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.ryyz.docview.R
import com.ryyz.docview.core.TempCache
import com.ryyz.docview.model.PresentationModel
import java.io.FileOutputStream

@SuppressLint("ViewConstructor")
class SlideViewerView(
    context: Context,
    private val presentation: PresentationModel,
    tempCache: TempCache,
    private val onSearchCount: (active: Int, total: Int) -> Unit
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private val bitmapCache = SlideBitmapCache(tempCache.mediaDir)
    private val pager: ViewPager2
    private val indicator: TextView
    private val adapter: SlidePagerAdapter

    private var currentQuery: String? = null
    private var matchingSlides: List<Int> = emptyList()
    private var matchCursor = -1

    init {
        setBackgroundColor(Color.BLACK)

        adapter = SlidePagerAdapter()
        pager = ViewPager2(context).apply {
            orientation = ViewPager2.ORIENTATION_HORIZONTAL
            adapter = this@SlideViewerView.adapter
            offscreenPageLimit = 1
        }
        addView(pager, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        indicator = TextView(context).apply {
            text = context.getString(R.string.slide_indicator, 1, presentation.slides.size)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setPadding((14 * density).toInt(), (7 * density).toInt(), (14 * density).toInt(), (7 * density).toInt())
            background = GradientDrawable().apply {
                setColor(0xAA000000.toInt())
                cornerRadius = 18f * density
            }
            setOnClickListener { showSlidePicker() }
        }
        val lp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        lp.bottomMargin = (18 * density).toInt()
        addView(indicator, lp)

        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                indicator.text = context.getString(R.string.slide_indicator, position + 1, presentation.slides.size)
            }
        })
    }

    fun copyCurrentSlideText() {
        val slide = presentation.slides.getOrNull(pager.currentItem) ?: return
        val txt = slide.extractPlainText()
        if (txt.isEmpty()) {
            Toast.makeText(context, R.string.empty_document, Toast.LENGTH_SHORT).show()
            return
        }
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("slide", txt))
        Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show()
    }

    fun search(query: String) {
        val q = query.trim()
        if (q.isEmpty()) {
            clearSearch()
            return
        }
        currentQuery = q
        matchingSlides = presentation.slides.mapIndexedNotNull { idx, slide ->
            if (slide.extractPlainText().contains(q, ignoreCase = true)) idx else null
        }
        adapter.notifyDataSetChanged()
        if (matchingSlides.isEmpty()) {
            matchCursor = -1
            onSearchCount(0, 0)
        } else {
            matchCursor = 0
            pager.setCurrentItem(matchingSlides[0], true)
            onSearchCount(1, matchingSlides.size)
        }
    }

    fun nextMatch() {
        if (matchingSlides.isEmpty()) return
        matchCursor = (matchCursor + 1) % matchingSlides.size
        pager.setCurrentItem(matchingSlides[matchCursor], true)
        onSearchCount(matchCursor + 1, matchingSlides.size)
    }

    fun prevMatch() {
        if (matchingSlides.isEmpty()) return
        matchCursor = if (matchCursor - 1 < 0) matchingSlides.lastIndex else matchCursor - 1
        pager.setCurrentItem(matchingSlides[matchCursor], true)
        onSearchCount(matchCursor + 1, matchingSlides.size)
    }

    fun clearSearch() {
        currentQuery = null
        matchingSlides = emptyList()
        matchCursor = -1
        adapter.notifyDataSetChanged()
        onSearchCount(0, 0)
    }

    fun destroySafely() {
        bitmapCache.clear()
    }

    private fun showSlidePicker() {
        val dialog = BottomSheetDialog(context)
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt(), (12 * density).toInt())
        }
        val title = TextView(context).apply {
            text = context.getString(R.string.choose_slide)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.dv_on_surface))
            setPadding((4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt(), (10 * density).toInt())
        }
        val rv = RecyclerView(context).apply {
            layoutManager = GridLayoutManager(context, 3)
            adapter = ThumbAdapter { idx ->
                pager.setCurrentItem(idx, false)
                dialog.dismiss()
            }
        }
        container.addView(title)
        container.addView(rv, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, (360 * density).toInt()))
        dialog.setContentView(container)
        dialog.show()
    }

    fun createPrintAdapter(docName: String): PrintDocumentAdapter {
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
                callback.onLayoutFinished(
                    PrintDocumentInfo.Builder(docName)
                        .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                        .setPageCount(presentation.slides.size)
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
                try {
                    for (i in presentation.slides.indices) {
                        if (cancellationSignal?.isCanceled == true) {
                            callback.onWriteCancelled()
                            pdf.close()
                            return
                        }
                        val page = pdf.startPage(i)
                        SlideRenderer.drawSlide(
                            canvas = page.canvas,
                            slide = presentation.slides[i],
                            presW = presentation.widthPt,
                            presH = presentation.heightPt,
                            canvasW = page.info.pageWidth.toFloat(),
                            canvasH = page.info.pageHeight.toFloat(),
                            bitmapCache = bitmapCache
                        )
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

    private inner class SlidePagerAdapter : RecyclerView.Adapter<SlideVH>() {
        override fun getItemCount(): Int = presentation.slides.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SlideVH {
            val view = SlideCanvasView(
                context = parent.context,
                presW = presentation.widthPt,
                presH = presentation.heightPt,
                bitmapCache = bitmapCache,
                onZoomChanged = { zoomed -> pager.isUserInputEnabled = !zoomed }
            ).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            return SlideVH(view)
        }

        override fun onBindViewHolder(holder: SlideVH, position: Int) {
            holder.canvasView.highlightQuery = currentQuery
            holder.canvasView.slide = presentation.slides[position]
        }
    }

    private class SlideVH(val canvasView: SlideCanvasView) : RecyclerView.ViewHolder(canvasView)

    private inner class ThumbAdapter(private val onPick: (Int) -> Unit) : RecyclerView.Adapter<ThumbVH>() {
        private val aspect = (presentation.heightPt / presentation.widthPt).coerceIn(0.4f, 1.4f)

        override fun getItemCount(): Int = presentation.slides.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ThumbVH {
            val card = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((4 * density).toInt(), (4 * density).toInt(), (4 * density).toInt(), (8 * density).toInt())
            }
            val thumbW = (104 * density).toInt()
            val thumbH = (thumbW * aspect).toInt()
            val iv = ImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setBackgroundColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, thumbH)
            }
            val label = TextView(parent.context).apply {
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTextColor(ContextCompat.getColor(context, R.color.dv_on_surface))
                setPadding(0, (4 * density).toInt(), 0, 0)
            }
            card.addView(iv)
            card.addView(label)
            return ThumbVH(card, iv, label)
        }

        override fun onBindViewHolder(holder: ThumbVH, position: Int) {
            val slide = presentation.slides[position]
            val tw = 160
            val th = (tw * aspect).toInt().coerceAtLeast(60)
            val bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.RGB_565)
            val canvas = Canvas(bmp)
            SlideRenderer.drawSlide(canvas, slide, presentation.widthPt, presentation.heightPt, tw.toFloat(), th.toFloat(), bitmapCache)
            holder.image.setImageBitmap(bmp)
            holder.label.text = if (position == pager.currentItem) "[${position + 1}]" else "${position + 1}"
            holder.itemView.setOnClickListener { onPick(position) }
        }
    }

    private class ThumbVH(root: View, val image: ImageView, val label: TextView) : RecyclerView.ViewHolder(root)
}
