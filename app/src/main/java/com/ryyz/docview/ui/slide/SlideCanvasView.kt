package com.ryyz.docview.ui.slide

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.util.LruCache
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.ryyz.docview.core.Limits
import com.ryyz.docview.model.SlideAlign
import com.ryyz.docview.model.SlideElement
import com.ryyz.docview.model.SlideModel
import com.ryyz.docview.model.SlideParagraph
import com.ryyz.docview.model.SlideShapeKind
import com.ryyz.docview.model.SlideVAlign
import java.io.File
import kotlin.math.min

class SlideBitmapCache(private val mediaDir: File) {
    private val cache = object : LruCache<String, Bitmap>(16 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    fun get(fileName: String, maxDim: Int = Limits.MAX_IMAGE_DIM_PX): Bitmap? {
        cache.get(fileName)?.let { return it }
        val f = File(mediaDir, fileName)
        if (!f.exists()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val bmp = runCatching { BitmapFactory.decodeFile(f.absolutePath, opts) }.getOrNull() ?: return null
        cache.put(fileName, bmp)
        return bmp
    }

    fun clear() {
        cache.evictAll()
    }
}

object SlideRenderer {
    fun drawSlide(
        canvas: Canvas,
        slide: SlideModel,
        presW: Float,
        presH: Float,
        canvasW: Float,
        canvasH: Float,
        bitmapCache: SlideBitmapCache?,
        highlightQuery: String? = null
    ) {
        if (presW <= 0f || presH <= 0f || canvasW <= 0f || canvasH <= 0f) return
        val scale = min(canvasW / presW, canvasH / presH)
        val drawW = presW * scale
        val drawH = presH * scale
        val offX = (canvasW - drawW) * 0.5f
        val offY = (canvasH - drawH) * 0.5f

        canvas.save()
        canvas.translate(offX, offY)
        canvas.scale(scale, scale)
        canvas.clipRect(0f, 0f, presW, presH)

        // Slide background
        val bgPaint = Paint()
        if (slide.bgGradientEndColor != 0) {
            bgPaint.shader = LinearGradient(0f, 0f, presW, presH, slide.bgColor, slide.bgGradientEndColor, Shader.TileMode.CLAMP)
        } else {
            bgPaint.color = slide.bgColor
        }
        canvas.drawRect(0f, 0f, presW, presH, bgPaint)

        slide.bgImageFileName?.let { name ->
            bitmapCache?.get(name)?.let { bmp ->
                canvas.drawBitmap(bmp, null, RectF(0f, 0f, presW, presH), null)
            }
        }

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        val rect = RectF()

        for (el in slide.elements) {
            when (el) {
                is SlideElement.Shape -> drawShape(canvas, el, fillPaint, strokePaint, textPaint, rect, highlightQuery)
                is SlideElement.Image -> {
                    bitmapCache?.get(el.mediaFileName)?.let { bmp ->
                        rect.set(el.x, el.y, el.x + el.w, el.y + el.h)
                        canvas.drawBitmap(bmp, null, rect, null)
                    }
                }
                is SlideElement.Table -> drawTable(canvas, el, fillPaint, strokePaint, textPaint, rect, highlightQuery)
            }
        }
        canvas.restore()
    }

    private fun drawShape(
        canvas: Canvas,
        el: SlideElement.Shape,
        fillPaint: Paint,
        strokePaint: Paint,
        textPaint: TextPaint,
        rect: RectF,
        highlightQuery: String?
    ) {
        canvas.save()
        if (el.rotationDeg != 0f) {
            canvas.rotate(el.rotationDeg, el.x + el.w * 0.5f, el.y + el.h * 0.5f)
        }
        rect.set(el.x, el.y, el.x + el.w, el.y + el.h)

        if (el.kind == SlideShapeKind.LINE || el.kind == SlideShapeKind.ARROW_LINE) {
            if (el.strokeColor != 0) {
                strokePaint.color = el.strokeColor
                strokePaint.strokeWidth = el.strokeWidthPt
                canvas.drawLine(el.x, el.y, el.x + el.w, el.y + el.h, strokePaint)
            }
            canvas.restore()
            return
        }

        if (el.fillColor != 0) {
            fillPaint.shader = if (el.gradientEndColor != 0) {
                LinearGradient(rect.left, rect.top, rect.right, rect.bottom, el.fillColor, el.gradientEndColor, Shader.TileMode.CLAMP)
            } else null
            fillPaint.color = el.fillColor
            when (el.kind) {
                SlideShapeKind.ROUND_RECT -> {
                    val r = min(rect.width(), rect.height()) * 0.12f
                    canvas.drawRoundRect(rect, r, r, fillPaint)
                }
                SlideShapeKind.ELLIPSE -> canvas.drawOval(rect, fillPaint)
                else -> canvas.drawRect(rect, fillPaint)
            }
            fillPaint.shader = null
        }

        if (el.strokeColor != 0) {
            strokePaint.color = el.strokeColor
            strokePaint.strokeWidth = el.strokeWidthPt
            when (el.kind) {
                SlideShapeKind.ROUND_RECT -> {
                    val r = min(rect.width(), rect.height()) * 0.12f
                    canvas.drawRoundRect(rect, r, r, strokePaint)
                }
                SlideShapeKind.ELLIPSE -> canvas.drawOval(rect, strokePaint)
                else -> canvas.drawRect(rect, strokePaint)
            }
        }

        if (el.paragraphs.isNotEmpty() && el.w > 4f) {
            drawParagraphs(canvas, el.paragraphs, rect, el.vAlign, textPaint, highlightQuery)
        }
        canvas.restore()
    }

    private fun drawTable(
        canvas: Canvas,
        el: SlideElement.Table,
        fillPaint: Paint,
        strokePaint: Paint,
        textPaint: TextPaint,
        rect: RectF,
        highlightQuery: String?
    ) {
        val totalColW = el.colWidths.sum().takeIf { it > 0f } ?: el.w
        val totalRowH = el.rowHeights.sum().takeIf { it > 0f } ?: el.h
        val sx = el.w / totalColW
        val sy = el.h / totalRowH
        var cy = el.y
        for (r in el.cells.indices) {
            val rh = (el.rowHeights.getOrElse(r) { 28f }) * sy
            var cx = el.x
            val row = el.cells[r]
            for (c in row.indices) {
                val cw = (el.colWidths.getOrElse(c) { 80f }) * sx
                val cell = row[c]
                if (!cell.covered) {
                    val spanW = (0 until cell.colSpan.coerceAtLeast(1)).sumOf { k ->
                        ((el.colWidths.getOrElse(c + k) { 80f }) * sx).toDouble()
                    }.toFloat()
                    val spanH = (0 until cell.rowSpan.coerceAtLeast(1)).sumOf { k ->
                        ((el.rowHeights.getOrElse(r + k) { 28f }) * sy).toDouble()
                    }.toFloat()
                    rect.set(cx, cy, cx + spanW, cy + spanH)
                    if (cell.fillColor != 0) {
                        fillPaint.color = cell.fillColor
                        canvas.drawRect(rect, fillPaint)
                    }
                    strokePaint.color = cell.borderColor
                    strokePaint.strokeWidth = 0.7f
                    canvas.drawRect(rect, strokePaint)
                    if (cell.paragraphs.isNotEmpty()) {
                        drawParagraphs(canvas, cell.paragraphs, rect, SlideVAlign.MIDDLE, textPaint, highlightQuery, pad = 3f)
                    }
                }
                cx += cw
            }
            cy += rh
        }
    }

    private fun drawParagraphs(
        canvas: Canvas,
        paragraphs: List<SlideParagraph>,
        bounds: RectF,
        vAlign: SlideVAlign,
        textPaint: TextPaint,
        highlightQuery: String?,
        pad: Float = 6f
    ) {
        val availW = (bounds.width() - pad * 2f).toInt().coerceAtLeast(1)
        val layouts = ArrayList<StaticLayout>()
        var totalH = 0
        val q = highlightQuery?.takeIf { it.isNotBlank() }

        for (para in paragraphs) {
            val ssb = SpannableStringBuilder()
            if (para.bullet != null && para.runs.isNotEmpty()) {
                val bStart = ssb.length
                ssb.append("${para.bullet} ")
                val first = para.runs.first()
                ssb.setSpan(ForegroundColorSpan(first.color), bStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                ssb.setSpan(RelativeSizeSpan(first.fontSizePt / 16f), bStart, ssb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            for (run in para.runs) {
                val start = ssb.length
                ssb.append(run.text)
                val end = ssb.length
                if (end > start) {
                    ssb.setSpan(ForegroundColorSpan(run.color), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    ssb.setSpan(RelativeSizeSpan(run.fontSizePt / 16f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    val style = when {
                        run.bold && run.italic -> Typeface.BOLD_ITALIC
                        run.bold -> Typeface.BOLD
                        run.italic -> Typeface.ITALIC
                        else -> Typeface.NORMAL
                    }
                    if (style != Typeface.NORMAL) {
                        ssb.setSpan(StyleSpan(style), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    if (run.underline) {
                        ssb.setSpan(UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
            }
            if (q != null) {
                val fullStr = ssb.toString()
                var from = 0
                while (true) {
                    val idx = fullStr.indexOf(q, from, ignoreCase = true)
                    if (idx < 0) break
                    ssb.setSpan(
                        android.text.style.BackgroundColorSpan(0x99FFEB3B.toInt()),
                        idx, idx + q.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    from = idx + q.length
                }
            }
            if (ssb.isEmpty()) continue
            textPaint.textSize = 16f
            textPaint.color = Color.BLACK
            val align = when (para.align) {
                SlideAlign.CENTER -> Layout.Alignment.ALIGN_CENTER
                SlideAlign.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
                SlideAlign.LEFT -> Layout.Alignment.ALIGN_NORMAL
            }
            val sl = StaticLayout.Builder.obtain(ssb, 0, ssb.length, textPaint, availW)
                .setAlignment(align)
                .setLineSpacing(2f, 1.08f)
                .setIncludePad(false)
                .build()
            layouts.add(sl)
            totalH += sl.height + 4
        }

        if (layouts.isEmpty()) return
        var y = when (vAlign) {
            SlideVAlign.TOP -> bounds.top + pad
            SlideVAlign.BOTTOM -> bounds.bottom - pad - totalH
            SlideVAlign.MIDDLE -> bounds.centerY() - totalH * 0.5f
        }
        canvas.save()
        canvas.clipRect(bounds.left, bounds.top, bounds.right, bounds.bottom)
        for (sl in layouts) {
            canvas.save()
            canvas.translate(bounds.left + pad, y)
            sl.draw(canvas)
            canvas.restore()
            y += sl.height + 4
        }
        canvas.restore()
    }
}

@SuppressLint("ViewConstructor")
class SlideCanvasView(
    context: Context,
    private val presW: Float,
    private val presH: Float,
    private val bitmapCache: SlideBitmapCache?,
    private val onZoomChanged: ((zoomed: Boolean) -> Unit)? = null
) : View(context) {

    var slide: SlideModel? = null
        set(value) {
            field = value
            resetZoom()
            invalidate()
        }

    var highlightQuery: String? = null
        set(value) {
            field = value
            invalidate()
        }

    private var scale = 1f
    private var tx = 0f
    private var ty = 0f

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val prev = scale
            scale = (scale * detector.scaleFactor).coerceIn(1f, 4f)
            val ratio = scale / prev
            tx = (tx - detector.focusX) * ratio + detector.focusX
            ty = (ty - detector.focusY) * ratio + detector.focusY
            clampPan()
            onZoomChanged?.invoke(scale > 1.05f)
            invalidate()
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (scale > 1.05f) {
                resetZoom()
            } else {
                scale = 2.2f
                tx = width * 0.5f - e.x * scale
                ty = height * 0.5f - e.y * scale
                clampPan()
                onZoomChanged?.invoke(true)
            }
            invalidate()
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (scale > 1.05f) {
                tx -= dx
                ty -= dy
                clampPan()
                invalidate()
                return true
            }
            return false
        }
    })

    fun resetZoom() {
        scale = 1f
        tx = 0f
        ty = 0f
        onZoomChanged?.invoke(false)
    }

    private fun clampPan() {
        val maxDx = (width * (scale - 1f)) * 0.5f + width * 0.5f * (scale - 1f)
        val minTx = width - width * scale
        val minTy = height - height * scale
        tx = tx.coerceIn(minTx, 0f)
        ty = ty.coerceIn(minTy, 0f)
        if (scale <= 1f) { tx = 0f; ty = 0f }
        // silence unused warning
        @Suppress("UNUSED_EXPRESSION") maxDx
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (onZoomChanged == null) return super.onTouchEvent(event)
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        val zoomed = scale > 1.05f || scaleDetector.isInProgress
        parent?.requestDisallowInterceptTouchEvent(zoomed)
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val s = slide ?: return
        canvas.save()
        canvas.translate(tx, ty)
        canvas.scale(scale, scale)
        SlideRenderer.drawSlide(canvas, s, presW, presH, width.toFloat(), height.toFloat(), bitmapCache, highlightQuery)
        canvas.restore()
    }
}
