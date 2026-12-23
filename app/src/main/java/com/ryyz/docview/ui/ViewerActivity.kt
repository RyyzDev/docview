package com.ryyz.docview.ui

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.print.PrintManager
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.MenuItem
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.ryyz.docview.R
import com.ryyz.docview.core.DecryptOutcome
import com.ryyz.docview.core.DocumentDecryptor
import com.ryyz.docview.core.DocumentFormat
import com.ryyz.docview.core.DocumentResolver
import com.ryyz.docview.core.FileTooLargeException
import com.ryyz.docview.core.Limits
import com.ryyz.docview.core.TempCache
import com.ryyz.docview.model.PresentationModel
import com.ryyz.docview.model.WorkbookModel
import com.ryyz.docview.parser.DocParser
import com.ryyz.docview.parser.DocxParser
import com.ryyz.docview.parser.ParsedWordContent
import com.ryyz.docview.parser.PptParser
import com.ryyz.docview.parser.PptxParser
import com.ryyz.docview.parser.XlsParser
import com.ryyz.docview.parser.XlsxParser
import com.ryyz.docview.ui.sheet.SheetViewerView
import com.ryyz.docview.ui.slide.SlideViewerView
import com.ryyz.docview.ui.word.WordViewerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.apache.poi.EncryptedDocumentException
import org.apache.poi.util.IOUtils
import java.io.File

class ViewerActivity : AppCompatActivity() {

    private lateinit var root: LinearLayout
    private lateinit var toolbar: MaterialToolbar
    private lateinit var searchBar: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var searchCount: TextView
    private lateinit var toolbarDivider: View
    private lateinit var viewerContainer: FrameLayout
    private lateinit var loadingView: View
    private lateinit var errorView: TextView

    private lateinit var tempCache: TempCache
    private var sourceUri: Uri? = null
    private var sourceFile: File? = null
    private var workingFile: File? = null
    private var displayName: String = "Dokumen"
    private var activeFormat: DocumentFormat = DocumentFormat.UNKNOWN

    private var wordView: WordViewerView? = null
    private var sheetView: SheetViewerView? = null
    private var slideView: SlideViewerView? = null
    private var isFullscreen = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        IOUtils.setByteArrayMaxOverride(Limits.MAX_IMAGE_BYTES * 2)
        TempCache.sweepStale(cacheDir)
        tempCache = TempCache(cacheDir)

        setContentView(R.layout.activity_viewer)
        bindViews()
        applyWindowInsets()
        setupToolbarAndSearch()

        val uri = intent?.data
        if (uri == null) {
            showError(getString(R.string.no_file_uri))
            return
        }
        sourceUri = uri
        displayName = queryDisplayName(uri)
        toolbar.title = displayName
        loadFromUri(uri)
    }

    private fun bindViews() {
        root = findViewById(R.id.root)
        toolbar = findViewById(R.id.toolbar)
        searchBar = findViewById(R.id.searchBar)
        searchInput = findViewById(R.id.searchInput)
        searchCount = findViewById(R.id.searchCount)
        toolbarDivider = findViewById(R.id.toolbarDivider)
        viewerContainer = findViewById(R.id.viewerContainer)
        loadingView = findViewById(R.id.loadingView)
        errorView = findViewById(R.id.errorView)
    }

    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            if (isFullscreen) {
                v.setPadding(0, 0, 0, 0)
            } else {
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            }
            insets
        }
    }

    private fun setupToolbarAndSearch() {
        toolbar.inflateMenu(R.menu.menu_viewer)
        toolbar.setNavigationOnClickListener { finish() }
        toolbar.setOnMenuItemClickListener { item -> handleMenuClick(item) }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                runSearch(s?.toString().orEmpty())
            }
        })
        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                runSearch(searchInput.text?.toString().orEmpty())
                true
            } else false
        }
        findViewById<ImageButton>(R.id.searchPrev).setOnClickListener {
            wordView?.prevMatch() ?: sheetView?.prevMatch() ?: slideView?.prevMatch()
        }
        findViewById<ImageButton>(R.id.searchNext).setOnClickListener {
            wordView?.nextMatch() ?: sheetView?.nextMatch() ?: slideView?.nextMatch()
        }
        findViewById<ImageButton>(R.id.searchClose).setOnClickListener { closeSearch() }
    }

    private fun handleMenuClick(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_search -> {
                toggleSearch()
                true
            }
            R.id.action_paper_theme -> {
                val dark = wordView?.toggleDarkPaper() ?: return true
                item.title = getString(if (dark) R.string.paper_light else R.string.paper_dark)
                true
            }
            R.id.action_fullscreen -> {
                toggleFullscreen()
                true
            }
            R.id.action_copy_slide -> {
                slideView?.copyCurrentSlideText()
                true
            }
            R.id.action_print -> {
                startPrint()
                true
            }
            R.id.action_share -> {
                shareDocument()
                true
            }
            else -> false
        }
    }

    private fun loadFromUri(uri: Uri) {
        lifecycleScope.launch {
            try {
                val localFile = withContext(Dispatchers.IO) {
                    val f = tempCache.newTempFile("src", displayName.substringAfterLast('.', "bin"))
                    val stream = contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("Stream tidak tersedia")
                    stream.use { tempCache.copyLimited(it, f) }
                    f
                }
                sourceFile = localFile
                workingFile = localFile
                val format = withContext(Dispatchers.IO) {
                    DocumentResolver.detect(localFile, displayName)
                }
                activeFormat = format
                when (format) {
                    DocumentFormat.ENCRYPTED_OOXML -> promptPassword(isWrong = false, isLegacy = false)
                    DocumentFormat.DOCX, DocumentFormat.DOC,
                    DocumentFormat.XLSX, DocumentFormat.XLS,
                    DocumentFormat.PPTX, DocumentFormat.PPT -> parseAndDisplay(localFile, format, null)
                    DocumentFormat.UNKNOWN -> showError(getString(R.string.unsupported_format))
                }
            } catch (_: FileTooLargeException) {
                showError(getString(R.string.file_too_large))
            } catch (t: Throwable) {
                showError(getString(R.string.read_error, t.message ?: t.javaClass.simpleName))
            }
        }
    }

    private fun parseAndDisplay(file: File, format: DocumentFormat, password: String?) {
        loadingView.visibility = View.VISIBLE
        errorView.visibility = View.GONE
        toolbar.subtitle = format.name

        lifecycleScope.launch {
            try {
                val parsed = withContext(Dispatchers.IO) {
                    when (format) {
                        DocumentFormat.DOCX -> ParsedResult.Word(DocxParser.parse(file, tempCache))
                        DocumentFormat.DOC -> DocumentDecryptor.withLegacyPassword(password) {
                            ParsedResult.Word(DocParser.parse(file, tempCache))
                        }
                        DocumentFormat.XLSX -> ParsedResult.Sheet(XlsxParser.parse(file))
                        DocumentFormat.XLS -> DocumentDecryptor.withLegacyPassword(password) {
                            ParsedResult.Sheet(XlsParser.parse(file))
                        }
                        DocumentFormat.PPTX -> ParsedResult.Slide(PptxParser.parse(file, tempCache))
                        DocumentFormat.PPT -> DocumentDecryptor.withLegacyPassword(password) {
                            ParsedResult.Slide(PptParser.parse(file, tempCache))
                        }
                        else -> error("Format tidak didukung")
                    }
                }
                loadingView.visibility = View.GONE
                attachViewer(parsed)
            } catch (_: EncryptedDocumentException) {
                loadingView.visibility = View.GONE
                promptPassword(isWrong = password != null, isLegacy = true)
            } catch (t: Throwable) {
                loadingView.visibility = View.GONE
                if (t.cause is EncryptedDocumentException) {
                    promptPassword(isWrong = password != null, isLegacy = true)
                } else {
                    showError(getString(R.string.read_error, t.message ?: t.javaClass.simpleName))
                }
            }
        }
    }

    private fun attachViewer(parsed: ParsedResult) {
        clearActiveViewer()
        val menu = toolbar.menu
        menu.findItem(R.id.action_paper_theme)?.isVisible = false
        menu.findItem(R.id.action_fullscreen)?.isVisible = false
        menu.findItem(R.id.action_copy_slide)?.isVisible = false

        when (parsed) {
            is ParsedResult.Word -> {
                val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
                // Default to light paper for authentic print fidelity even in system dark mode.
                val view = WordViewerView(
                    context = this,
                    meta = parsed.content.meta,
                    bodyHtml = parsed.content.bodyHtml,
                    tempCache = tempCache,
                    initialDarkPaper = false,
                    onSearchCount = ::updateSearchCount
                )
                wordView = view
                viewerContainer.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                menu.findItem(R.id.action_paper_theme)?.apply {
                    isVisible = true
                    title = getString(if (view.isDarkPaper) R.string.paper_light else R.string.paper_dark)
                }
            }
            is ParsedResult.Sheet -> {
                val view = SheetViewerView(this, parsed.model, ::updateSearchCount)
                sheetView = view
                viewerContainer.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            }
            is ParsedResult.Slide -> {
                val view = SlideViewerView(this, parsed.model, tempCache, ::updateSearchCount)
                slideView = view
                viewerContainer.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                menu.findItem(R.id.action_fullscreen)?.isVisible = true
                menu.findItem(R.id.action_copy_slide)?.isVisible = true
            }
        }
    }

    private fun promptPassword(isWrong: Boolean, isLegacy: Boolean) {
        val input = EditText(this).apply {
            hint = getString(R.string.password_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, (12 * resources.displayMetrics.density).toInt(), pad, 0)
            if (isWrong) {
                addView(TextView(context).apply {
                    text = getString(R.string.password_wrong)
                    setTextColor(0xFFC62828.toInt())
                    setPadding(0, 0, 0, (8 * resources.displayMetrics.density).toInt())
                })
            }
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.password_title)
            .setView(wrap)
            .setCancelable(false)
            .setPositiveButton(R.string.password_open) { _, _ ->
                val pw = input.text?.toString().orEmpty()
                if (isLegacy) {
                    val f = workingFile ?: return@setPositiveButton
                    parseAndDisplay(f, activeFormat, pw)
                } else {
                    decryptAndOpenOoxml(pw)
                }
            }
            .setNegativeButton(R.string.cancel) { _, _ -> finish() }
            .show()
    }

    private fun decryptAndOpenOoxml(password: String) {
        val enc = sourceFile ?: return
        loadingView.visibility = View.VISIBLE
        lifecycleScope.launch {
            val outFile = tempCache.newTempFile("dec", "zip")
            val outcome = withContext(Dispatchers.IO) {
                DocumentDecryptor.decryptOoxml(enc, password, outFile)
            }
            when (outcome) {
                is DecryptOutcome.WrongPassword -> {
                    loadingView.visibility = View.GONE
                    promptPassword(isWrong = true, isLegacy = false)
                }
                is DecryptOutcome.Failed -> {
                    loadingView.visibility = View.GONE
                    showError(getString(R.string.read_error, outcome.message))
                }
                is DecryptOutcome.Success -> {
                    workingFile = outcome.file
                    val detected = withContext(Dispatchers.IO) {
                        DocumentResolver.detect(outcome.file, displayName)
                    }
                    activeFormat = detected
                    if (detected == DocumentFormat.DOCX || detected == DocumentFormat.XLSX || detected == DocumentFormat.PPTX) {
                        parseAndDisplay(outcome.file, detected, null)
                    } else {
                        loadingView.visibility = View.GONE
                        showError(getString(R.string.unsupported_format))
                    }
                }
            }
        }
    }

    private fun toggleSearch() {
        if (searchBar.visibility == View.VISIBLE) {
            closeSearch()
        } else {
            searchBar.visibility = View.VISIBLE
            searchInput.requestFocus()
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun closeSearch() {
        searchBar.visibility = View.GONE
        searchInput.setText("")
        searchCount.text = ""
        wordView?.clearSearch()
        sheetView?.clearSearch()
        slideView?.clearSearch()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(searchInput.windowToken, 0)
    }

    private fun runSearch(query: String) {
        wordView?.search(query) ?: sheetView?.search(query) ?: slideView?.search(query)
    }

    private fun updateSearchCount(active: Int, total: Int) {
        val q = searchInput.text?.toString().orEmpty()
        searchCount.text = when {
            q.isBlank() -> ""
            total == 0 -> getString(R.string.search_no_results)
            else -> getString(R.string.search_count, active, total)
        }
    }

    private fun toggleFullscreen() {
        isFullscreen = !isFullscreen
        if (isFullscreen) {
            toolbar.visibility = View.GONE
            toolbarDivider.visibility = View.GONE
            searchBar.visibility = View.GONE
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            setSystemBarsHidden(true)
        } else {
            toolbar.visibility = View.VISIBLE
            toolbarDivider.visibility = View.VISIBLE
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            setSystemBarsHidden(false)
        }
        toolbar.menu.findItem(R.id.action_fullscreen)?.setIcon(
            if (isFullscreen) R.drawable.ic_fullscreen_exit else R.drawable.ic_fullscreen
        )
        root.requestApplyInsets()
    }

    private fun setSystemBarsHidden(hidden: Boolean) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            val c = window.insetsController ?: return
            if (hidden) {
                c.hide(WindowInsets.Type.systemBars())
                c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                c.show(WindowInsets.Type.systemBars())
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (hidden) {
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            } else {
                View.SYSTEM_UI_FLAG_VISIBLE
            }
        }
    }

    private fun startPrint() {
        val adapter = wordView?.createAdapter(displayName)
            ?: sheetView?.createPrintAdapter(displayName)
            ?: slideView?.createPrintAdapter(displayName)
            ?: return
        runCatching {
            val pm = getSystemService(Context.PRINT_SERVICE) as PrintManager
            pm.print(displayName, adapter, null)
        }.onFailure { t ->
            Toast.makeText(this, getString(R.string.print_error, t.message ?: ""), Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareDocument() {
        val uri = sourceUri ?: return
        runCatching {
            val share = Intent(Intent.ACTION_SEND).apply {
                type = contentResolver.getType(uri) ?: "*/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(share, getString(R.string.share)))
        }.onFailure {
            Toast.makeText(this, R.string.share_error, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showError(message: String) {
        loadingView.visibility = View.GONE
        errorView.visibility = View.VISIBLE
        errorView.text = message
    }

    private fun clearActiveViewer() {
        wordView?.let { viewerContainer.removeView(it); it.destroySafely() }
        sheetView?.let { viewerContainer.removeView(it) }
        slideView?.let { viewerContainer.removeView(it); it.destroySafely() }
        wordView = null
        sheetView = null
        slideView = null
    }

    private fun queryDisplayName(uri: Uri): String {
        if (uri.scheme == "content") {
            runCatching {
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val name = c.getString(0)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "Dokumen"
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            isFullscreen -> toggleFullscreen()
            searchBar.visibility == View.VISIBLE -> closeSearch()
            else -> super.onBackPressed()
        }
    }

    override fun onDestroy() {
        clearActiveViewer()
        tempCache.close()
        super.onDestroy()
    }

    private sealed class ParsedResult {
        data class Word(val content: ParsedWordContent) : ParsedResult()
        data class Sheet(val model: WorkbookModel) : ParsedResult()
        data class Slide(val model: PresentationModel) : ParsedResult()
    }
}
