package com.ryyz.docview.ui.word

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.print.PrintDocumentAdapter
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import com.ryyz.docview.core.TempCache
import com.ryyz.docview.model.WordDocument
import com.ryyz.docview.parser.WordHtmlBuilder
import java.io.File

@SuppressLint("ViewConstructor")
class WordViewerView(
    context: Context,
    private val meta: WordDocument,
    private val bodyHtml: String,
    private val tempCache: TempCache,
    initialDarkPaper: Boolean,
    private val onSearchCount: (active: Int, total: Int) -> Unit
) : WebView(context) {

    var isDarkPaper: Boolean = initialDarkPaper
        private set

    private val htmlFile = File(tempCache.sessionDir, meta.htmlFileName)

    init {
        configureSafeSettings()
        setFindListener { activeOrdinal, numberOfMatches, isDone ->
            if (isDone) {
                val active = if (numberOfMatches > 0) activeOrdinal + 1 else 0
                onSearchCount(active, numberOfMatches)
            }
        }
        renderHtml()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureSafeSettings() {
        val s: WebSettings = settings
        s.javaScriptEnabled = false
        s.allowFileAccess = false
        s.allowContentAccess = false
        @Suppress("DEPRECATION")
        s.allowFileAccessFromFileURLs = false
        @Suppress("DEPRECATION")
        s.allowUniversalAccessFromFileURLs = false
        s.blockNetworkLoads = true
        s.blockNetworkImage = false // images served locally by WebViewAssetLoader
        s.loadsImagesAutomatically = true
        s.supportZoom()
        s.setSupportZoom(true)
        s.builtInZoomControls = true
        s.displayZoomControls = false
        s.useWideViewPort = true
        s.loadWithOverviewMode = true
        s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        s.cacheMode = WebSettings.LOAD_NO_CACHE
        s.safeBrowsingEnabled = true
        setNetworkAvailable(false)

        val assetLoader = WebViewAssetLoader.Builder()
            .setDomain(WordHtmlBuilder.ASSET_HOST)
            .addPathHandler("/", WebViewAssetLoader.InternalStoragePathHandler(context, tempCache.sessionDir))
            .build()

        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? {
                val url = request.url
                return if (url.scheme == "https" && url.host == WordHtmlBuilder.ASSET_HOST) {
                    assetLoader.shouldInterceptRequest(url)
                } else {
                    // Block all external requests strictly offline.
                    WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), "".byteInputStream())
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                val scheme = uri.scheme?.lowercase()
                if (scheme == "https" || scheme == "http" || scheme == "mailto") {
                    if (uri.host != WordHtmlBuilder.ASSET_HOST) {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                        }
                    }
                }
                return true
            }
        }
    }

    fun toggleDarkPaper(): Boolean {
        isDarkPaper = !isDarkPaper
        renderHtml()
        return isDarkPaper
    }

    private fun renderHtml() {
        val fullHtml = WordHtmlBuilder.wrapPage(
            bodyHtml = bodyHtml,
            pageWidthPt = meta.pageWidthPt,
            pageHeightPt = meta.pageHeightPt,
            marginTopPt = meta.marginTopPt,
            marginRightPt = meta.marginRightPt,
            marginBottomPt = meta.marginBottomPt,
            marginLeftPt = meta.marginLeftPt,
            darkPaper = isDarkPaper
        )
        htmlFile.writeText(fullHtml, Charsets.UTF_8)
        loadUrl("https://${WordHtmlBuilder.ASSET_HOST}/${meta.htmlFileName}")
    }

    fun search(query: String) {
        if (query.isBlank()) {
            clearMatches()
            onSearchCount(0, 0)
        } else {
            findAllAsync(query)
        }
    }

    fun nextMatch() = findNext(true)
    fun prevMatch() = findNext(false)

    fun clearSearch() {
        clearMatches()
        onSearchCount(0, 0)
    }

    fun createAdapter(jobName: String): PrintDocumentAdapter = createPrintDocumentAdapter(jobName)

    fun destroySafely() {
        stopLoading()
        loadUrl("about:blank")
        clearHistory()
        destroy()
    }
}
