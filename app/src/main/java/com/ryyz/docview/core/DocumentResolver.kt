package com.ryyz.docview.core

import org.apache.poi.poifs.filesystem.POIFSFileSystem
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipInputStream

enum class DocumentFormat {
    DOCX,
    DOC,
    XLSX,
    XLS,
    PPTX,
    PPT,
    ENCRYPTED_OOXML,
    UNKNOWN
}

object DocumentResolver {
    private val ZIP_MAGIC = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
    private val ZIP_EMPTY = byteArrayOf(0x50, 0x4B, 0x05, 0x06)
    private val OLE2_MAGIC = byteArrayOf(
        0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(),
        0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte()
    )

    fun detect(file: File, displayName: String? = null): DocumentFormat {
        if (!file.exists() || file.length() < 4L) return DocumentFormat.UNKNOWN
        val header = ByteArray(8)
        val n = FileInputStream(file).use { it.read(header) }
        if (n >= 4 && (header.startsWith(ZIP_MAGIC) || header.startsWith(ZIP_EMPTY))) {
            return detectOoxmlZip(file)
        }
        if (n >= 8 && header.startsWith(OLE2_MAGIC)) {
            return detectOle2(file, displayName)
        }
        return DocumentFormat.UNKNOWN
    }

    private fun detectOoxmlZip(file: File): DocumentFormat {
        var count = 0
        var hasWord = false
        var hasXl = false
        var hasPpt = false
        runCatching {
            ZipInputStream(file.inputStream().buffered()).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    count++
                    if (count > Limits.MAX_ZIP_ENTRIES) break
                    val name = entry.name.lowercase()
                    when {
                        name == "word/document.xml" || name.startsWith("word/") -> hasWord = true
                        name == "xl/workbook.xml" || name.startsWith("xl/") -> hasXl = true
                        name == "ppt/presentation.xml" || name.startsWith("ppt/") -> hasPpt = true
                    }
                    if (hasWord || hasXl || hasPpt) break
                }
            }
        }
        return when {
            hasWord -> DocumentFormat.DOCX
            hasXl -> DocumentFormat.XLSX
            hasPpt -> DocumentFormat.PPTX
            else -> DocumentFormat.UNKNOWN
        }
    }

    private fun detectOle2(file: File, displayName: String?): DocumentFormat {
        return runCatching {
            POIFSFileSystem(file, true).use { fs ->
                val root = fs.root
                when {
                    root.hasEntry("EncryptionInfo") && root.hasEntry("EncryptedPackage") ->
                        DocumentFormat.ENCRYPTED_OOXML
                    root.hasEntry("WordDocument") -> DocumentFormat.DOC
                    root.hasEntry("Workbook") || root.hasEntry("Book") -> DocumentFormat.XLS
                    root.hasEntry("PowerPoint Document") -> DocumentFormat.PPT
                    else -> fromExtension(displayName)
                }
            }
        }.getOrElse { fromExtension(displayName) }
    }

    fun fromExtension(name: String?): DocumentFormat {
        val ext = name?.substringAfterLast('.', "")?.lowercase().orEmpty()
        return when (ext) {
            "docx", "docm" -> DocumentFormat.DOCX
            "doc" -> DocumentFormat.DOC
            "xlsx", "xlsm" -> DocumentFormat.XLSX
            "xls" -> DocumentFormat.XLS
            "pptx", "pptm" -> DocumentFormat.PPTX
            "ppt" -> DocumentFormat.PPT
            else -> DocumentFormat.UNKNOWN
        }
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean {
        if (size < prefix.size) return false
        for (i in prefix.indices) {
            if (this[i] != prefix[i]) return false
        }
        return true
    }
}
