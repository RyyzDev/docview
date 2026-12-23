package com.ryyz.docview

import com.ryyz.docview.core.DecryptOutcome
import com.ryyz.docview.core.DocumentDecryptor
import com.ryyz.docview.core.DocumentFormat
import com.ryyz.docview.core.DocumentResolver
import com.ryyz.docview.core.TempCache
import com.ryyz.docview.parser.DocxParser
import com.ryyz.docview.parser.ExcelFormatUtil
import com.ryyz.docview.parser.OoxmlZip
import com.ryyz.docview.parser.PptParser
import com.ryyz.docview.parser.PptxParser
import com.ryyz.docview.parser.WordHtmlBuilder
import com.ryyz.docview.parser.XlsParser
import com.ryyz.docview.parser.XlsxParser
import org.apache.poi.EncryptedDocumentException
import org.apache.poi.hslf.usermodel.HSLFSlideShowImpl
import org.apache.poi.hssf.record.crypto.Biff8EncryptionKey
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.poifs.crypt.EncryptionInfo
import org.apache.poi.poifs.crypt.EncryptionMode
import org.apache.poi.poifs.crypt.Encryptor
import org.apache.poi.poifs.filesystem.POIFSFileSystem
import org.apache.poi.ss.usermodel.FillPatternType
import org.apache.poi.ss.usermodel.HorizontalAlignment
import org.apache.poi.ss.usermodel.IndexedColors
import org.apache.poi.ss.util.CellRangeAddress
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DocViewTest {
    private lateinit var tempDir: File
    private lateinit var tempCache: TempCache

    // 1x1 valid PNG
    private val tinyPng = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
        0x08, 0x02, 0x00, 0x00, 0x00, 0x90.toByte(), 0x77, 0x53, 0xDE.toByte(),
        0x00, 0x00, 0x00, 0x0C, 0x49, 0x44, 0x41, 0x54,
        0x08, 0x99.toByte(), 0x63, 0xF8.toByte(), 0xCF.toByte(), 0xC0.toByte(), 0x00, 0x00,
        0x03, 0x01, 0x01, 0x00, 0x18, 0xDD.toByte(), 0x8D.toByte(), 0xB0.toByte(),
        0x00, 0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44,
        0xAE.toByte(), 0x42, 0x60, 0x82.toByte()
    )

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("docview_test").toFile()
        tempCache = TempCache(tempDir)
    }

    @After
    fun tearDown() {
        tempCache.close()
        tempDir.deleteRecursively()
    }

    private fun writeZip(name: String, entries: Map<String, ByteArray>): File {
        val f = File(tempDir, name)
        ZipOutputStream(FileOutputStream(f)).use { zos ->
            entries.forEach { (k, v) ->
                zos.putNextEntry(ZipEntry(k))
                zos.write(v)
                zos.closeEntry()
            }
        }
        return f
    }

    private fun buildSampleDocx(name: String = "sample.bin"): File = writeZip(
        name,
        mapOf(
            "word/styles.xml" to """
                <w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:style w:type="paragraph" w:styleId="Heading1">
                    <w:name w:val="heading 1"/>
                    <w:rPr><w:b/><w:sz w:val="36"/></w:rPr>
                  </w:style>
                </w:styles>
            """.trimIndent().toByteArray(),
            "word/numbering.xml" to """
                <w:numbering xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:abstractNum w:abstractNumId="1">
                    <w:lvl w:ilvl="0"><w:numFmt w:val="decimal"/></w:lvl>
                  </w:abstractNum>
                  <w:num w:numId="5"><w:abstractNumId w:val="1"/></w:num>
                </w:numbering>
            """.trimIndent().toByteArray(),
            "word/_rels/document.xml.rels" to """
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rImg1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="media/pic.png"/>
                  <Relationship Id="rBad" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink" Target="javascript:alert(1)" TargetMode="External"/>
                </Relationships>
            """.trimIndent().toByteArray(),
            "word/media/pic.png" to tinyPng,
            "word/document.xml" to """
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                            xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
                            xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                  <w:body>
                    <w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Laporan Utama</w:t></w:r></w:p>
                    <w:p><w:r><w:rPr><w:b/><w:color w:val="CC0000"/></w:rPr><w:t>&lt;script&gt;alert(1)&lt;/script&gt;</w:t></w:r></w:p>
                    <w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="5"/></w:numPr></w:pPr><w:r><w:t>Item Satu</w:t></w:r></w:p>
                    <w:p><w:hyperlink r:id="rBad"><w:r><w:t>Tautan Aman</w:t></w:r></w:hyperlink></w:p>
                    <w:p><w:r><a:blip r:embed="rImg1"/></w:r></w:p>
                    <w:tbl>
                      <w:tr>
                        <w:tc><w:tcPr><w:gridSpan w:val="2"/><w:vMerge w:val="restart"/><w:shd w:fill="DCEBF6"/></w:tcPr><w:p><w:r><w:t>Gabung</w:t></w:r></w:p></w:tc>
                      </w:tr>
                      <w:tr>
                        <w:tc><w:tcPr><w:gridSpan w:val="2"/><w:vMerge/></w:tcPr><w:p/></w:tc>
                      </w:tr>
                    </w:tbl>
                    <w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440"/></w:sectPr>
                  </w:body>
                </w:document>
            """.trimIndent().toByteArray()
        )
    )

    private fun buildSampleXlsx(): File = writeZip(
        "sheet.bin",
        mapOf(
            "xl/_rels/workbook.xml.rels" to """
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                </Relationships>
            """.trimIndent().toByteArray(),
            "xl/workbook.xml" to """
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                          xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <sheets><sheet name="Penjualan" sheetId="1" r:id="rId1"/></sheets>
                </workbook>
            """.trimIndent().toByteArray(),
            "xl/sharedStrings.xml" to """
                <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <si><t>Produk</t></si>
                  <si><t>Kopi</t></si>
                </sst>
            """.trimIndent().toByteArray(),
            "xl/styles.xml" to """
                <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <fonts count="1"><font><b/><sz val="11"/></font></fonts>
                  <fills count="1"><fill><patternFill patternType="solid"><fgColor rgb="FFEEEEEE"/></patternFill></fill></fills>
                  <borders count="1"><border><bottom style="thin"/></border></borders>
                  <cellXfs count="2">
                    <xf numFmtId="0" fontId="0" fillId="0" borderId="0"/>
                    <xf numFmtId="9" fontId="0" fillId="0" borderId="0"/>
                  </cellXfs>
                </styleSheet>
            """.trimIndent().toByteArray(),
            "xl/worksheets/sheet1.xml" to """
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <cols><col min="1" max="1" width="20"/></cols>
                  <sheetData>
                    <row r="1" ht="24">
                      <c r="A1" t="s"><v>0</v></c>
                      <c r="B1" t="inlineStr"><is><t>Persen</t></is></c>
                    </row>
                    <row r="2">
                      <c r="A2" t="s"><v>1</v></c>
                      <c r="B2" s="1"><f>0.25</f><v>0.25</v></c>
                    </row>
                  </sheetData>
                  <mergeCells><mergeCell ref="A3:B3"/></mergeCells>
                </worksheet>
            """.trimIndent().toByteArray()
        )
    )

    private fun buildSamplePptx(): File = writeZip(
        "deck.bin",
        mapOf(
            "ppt/_rels/presentation.xml.rels" to """
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
                </Relationships>
            """.trimIndent().toByteArray(),
            "ppt/presentation.xml" to """
                <p:presentation xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                                xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <p:sldSz cx="12192000" cy="6858000"/>
                  <p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst>
                </p:presentation>
            """.trimIndent().toByteArray(),
            "ppt/slides/_rels/slide1.xml.rels" to """
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rImg" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="../media/logo.png"/>
                </Relationships>
            """.trimIndent().toByteArray(),
            "ppt/media/logo.png" to tinyPng,
            "ppt/slides/slide1.xml" to """
                <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                       xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                       xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <p:cSld>
                    <p:bg><p:bgPr><a:solidFill><a:srgbClr val="102030"/></a:solidFill></p:bgPr></p:bg>
                    <p:spTree>
                      <p:sp>
                        <p:nvSpPr><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr>
                        <p:spPr>
                          <a:xfrm><a:off x="635000" y="635000"/><a:ext cx="6350000" cy="1270000"/></a:xfrm>
                        </p:spPr>
                        <p:txBody>
                          <a:p><a:pPr algn="ctr"/><a:r><a:rPr sz="3200" b="1"><a:solidFill><a:srgbClr val="FFFFFF"/></a:solidFill></a:rPr><a:t>Judul Presentasi</a:t></a:r></a:p>
                        </p:txBody>
                      </p:sp>
                      <p:pic>
                        <p:blipFill><a:blip r:embed="rImg"/></p:blipFill>
                        <p:spPr><a:xfrm><a:off x="127000" y="127000"/><a:ext cx="635000" cy="635000"/></a:xfrm></p:spPr>
                      </p:pic>
                    </p:spTree>
                  </p:cSld>
                </p:sld>
            """.trimIndent().toByteArray()
        )
    )

    private fun encryptOoxml(plainZip: File, mode: EncryptionMode, password: String, outName: String): File {
        val outFile = File(tempDir, outName)
        POIFSFileSystem().use { fs ->
            val info = EncryptionInfo(mode)
            val enc = info.encryptor
            enc.confirmPassword(password)
            enc.getDataStream(fs).use { os ->
                plainZip.inputStream().use { it.copyTo(os) }
            }
            FileOutputStream(outFile).use { fs.writeFilesystem(it) }
        }
        return outFile
    }

    @Test
    fun docxParsesStylesTablesImagesAndEscapesXss() {
        val file = buildSampleDocx()
        assertEquals(DocumentFormat.DOCX, DocumentResolver.detect(file, "wrong.txt"))

        val parsed = DocxParser.parse(file, tempCache)
        assertTrue(parsed.bodyHtml.contains("<h1>"))
        assertTrue(parsed.bodyHtml.contains("Laporan Utama"))
        assertTrue(parsed.bodyHtml.contains("&lt;script&gt;alert(1)&lt;/script&gt;"))
        assertFalse(parsed.bodyHtml.contains("<script>"))
        assertFalse(parsed.bodyHtml.contains("javascript:"))
        assertTrue(parsed.bodyHtml.contains("<ol>"))
        assertTrue(parsed.bodyHtml.contains("colspan=\"2\""))
        assertTrue(parsed.bodyHtml.contains("rowspan=\"2\""))
        assertTrue(parsed.bodyHtml.contains(WordHtmlBuilder.MEDIA_PREFIX))
        assertEquals(1, tempCache.mediaDir.listFiles()?.size)
        assertEquals(595.3f, parsed.meta.pageWidthPt, 0.5f)
    }

    @Test
    fun xlsxParsesSharedStringsFormulasFormatsAndMerges() {
        val file = buildSampleXlsx()
        assertEquals(DocumentFormat.XLSX, DocumentResolver.detect(file, "mystery.bin"))

        val wb = XlsxParser.parse(file)
        assertEquals(1, wb.sheets.size)
        val sh = wb.sheets[0]
        assertEquals("Penjualan", sh.name)
        assertEquals("Produk", sh.rows[0]?.get(0)?.displayText)
        assertEquals("Persen", sh.rows[0]?.get(1)?.displayText)
        assertEquals("Kopi", sh.rows[1]?.get(0)?.displayText)
        assertEquals("25%", sh.rows[1]?.get(1)?.displayText)
        assertEquals("0.25", sh.rows[1]?.get(1)?.formula)
        assertEquals(1, sh.mergedRanges.size)
    }

    @Test
    fun pptxParsesSlidesBackgroundShapesTextAndImage() {
        val file = buildSamplePptx()
        assertEquals(DocumentFormat.PPTX, DocumentResolver.detect(file, "file.dat"))

        val pres = PptxParser.parse(file, tempCache)
        assertEquals(960f, pres.widthPt, 1f)
        assertEquals(540f, pres.heightPt, 1f)
        assertEquals(1, pres.slides.size)
        val s = pres.slides[0]
        assertEquals(0xFF102030.toInt(), s.bgColor)
        assertEquals("Judul Presentasi", s.title)
        assertTrue(s.extractPlainText().contains("Judul Presentasi"))
        assertEquals(1, tempCache.mediaDir.listFiles()?.size)
    }

    @Test
    fun xlsParsesRealBinaryAndPasswordProtection() {
        val xlsFile = File(tempDir, "legacy.xls")
        HSSFWorkbook().use { wb ->
            val sh = wb.createSheet("Kas")
            val style = wb.createCellStyle().apply {
                fillForegroundColor = IndexedColors.LIGHT_YELLOW.index
                fillPattern = FillPatternType.SOLID_FOREGROUND
                alignment = HorizontalAlignment.CENTER
            }
            val row = sh.createRow(0)
            row.createCell(0).apply { setCellValue("Total"); cellStyle = style }
            row.createCell(1).apply { setCellValue(4200.0) }
            sh.addMergedRegion(CellRangeAddress(2, 2, 0, 1))
            FileOutputStream(xlsFile).use { wb.write(it) }
        }
        assertEquals(DocumentFormat.XLS, DocumentResolver.detect(xlsFile, "x.bin"))
        val wb = XlsParser.parse(xlsFile)
        assertEquals("Kas", wb.sheets[0].name)
        assertEquals("Total", wb.sheets[0].rows[0]?.get(0)?.displayText)
        assertEquals("4200", wb.sheets[0].rows[0]?.get(1)?.displayText)
        assertEquals(1, wb.sheets[0].mergedRanges.size)

        // Password-protected .xls
        val encXls = File(tempDir, "secret.xls")
        Biff8EncryptionKey.setCurrentUserPassword("rahasia")
        try {
            HSSFWorkbook().use { wb2 ->
                wb2.createSheet("Rahasia").createRow(0).createCell(0).setCellValue("OK")
                FileOutputStream(encXls).use { wb2.write(it) }
            }
        } finally {
            Biff8EncryptionKey.setCurrentUserPassword(null)
        }
        var threwEncrypted = false
        try {
            XlsParser.parse(encXls)
        } catch (_: EncryptedDocumentException) {
            threwEncrypted = true
        }
        assertTrue(threwEncrypted)

        val unlocked = DocumentDecryptor.withLegacyPassword("rahasia") { XlsParser.parse(encXls) }
        assertEquals("OK", unlocked.sheets[0].rows[0]?.get(0)?.displayText)
    }

    @Test
    fun pptRecordParserReadsRealBinaryWithoutAwt() {
        val pptFile = File(tempDir, "legacy.ppt")
        HSLFSlideShowImpl.create().use { impl ->
            FileOutputStream(pptFile).use { impl.write(it) }
        }
        assertEquals(DocumentFormat.PPT, DocumentResolver.detect(pptFile, "x.bin"))
        val pres = PptParser.parse(pptFile, tempCache)
        assertTrue(pres.widthPt > 0f)
        assertTrue(pres.heightPt > 0f)
        assertTrue(pres.slides.isNotEmpty())
    }

    @Test
    fun decryptOoxmlSupportsAgileAndStandardWithoutPoiOoxml() {
        val plain = buildSampleDocx("plain_enc.docx")
        for (mode in listOf(EncryptionMode.agile, EncryptionMode.standard)) {
            val enc = encryptOoxml(plain, mode, "sandi123", "enc_${mode.name}.docx")
            assertEquals(DocumentFormat.ENCRYPTED_OOXML, DocumentResolver.detect(enc, "enc.docx"))

            val badOut = tempCache.newTempFile("bad", "zip")
            assertTrue(DocumentDecryptor.decryptOoxml(enc, "salah", badOut) is DecryptOutcome.WrongPassword)

            val okOut = tempCache.newTempFile("ok", "zip")
            val outcome = DocumentDecryptor.decryptOoxml(enc, "sandi123", okOut)
            assertTrue("Mode $mode failed: $outcome", outcome is DecryptOutcome.Success)
            assertEquals(DocumentFormat.DOCX, DocumentResolver.detect(okOut, "ok.docx"))
            val parsed = DocxParser.parse(okOut, tempCache)
            assertTrue(parsed.bodyHtml.contains("Laporan Utama"))
        }
    }

    @Test
    fun zipPathTraversalAndFormatsAreSafe() {
        assertNull(OoxmlZip.normalizePath("../../etc/passwd"))
        assertEquals("word/media/a.png", OoxmlZip.resolveTarget("word/", "media/a.png"))
        assertNull(OoxmlZip.resolveTarget("word/", "../../secret.xml"))
        assertEquals("01/01/2024", ExcelFormatUtil.formatNumeric("45292", 14, null, false))
        assertEquals("AA", ExcelFormatUtil.colIndexToName(26))
        assertEquals(Pair(1, 2), ExcelFormatUtil.cellRefToCoords("C2"))
        val html = WordHtmlBuilder.wrapPage("<p>Halo</p>", 595f, 842f, 56f, 56f, 56f, 56f, darkPaper = true)
        assertNotNull(html)
        assertFalse(html.contains("<script"))
        assertTrue(html.contains("#1E2328"))
    }
}
