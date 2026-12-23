package com.ryyz.docview.core

import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.util.UUID

class TempCache(private val baseCacheDir: File) : Closeable {
    val sessionDir: File = File(baseCacheDir, "doc_${UUID.randomUUID()}").apply { mkdirs() }
    val mediaDir: File = File(sessionDir, "media").apply { mkdirs() }

    fun newTempFile(prefix: String, ext: String): File {
        val safePrefix = prefix.replace(Regex("[^a-zA-Z0-9_-]"), "").ifEmpty { "tmp" }
        val safeExt = ext.replace(Regex("[^a-zA-Z0-9]"), "").ifEmpty { "bin" }
        return File(sessionDir, "${safePrefix}_${UUID.randomUUID()}.$safeExt")
    }

    fun copyLimited(input: InputStream, target: File, maxBytes: Long = Limits.MAX_INPUT_FILE_BYTES): Long {
        var total = 0L
        val buffer = ByteArray(16 * 1024)
        target.outputStream().use { out ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                total += read
                if (total > maxBytes) {
                    out.close()
                    target.delete()
                    throw FileTooLargeException("File exceeds ${maxBytes / (1024 * 1024)} MB limit")
                }
                out.write(buffer, 0, read)
            }
        }
        return total
    }

    fun saveMedia(bytes: ByteArray, hintExt: String): String {
        val safeExt = hintExt.lowercase().replace(Regex("[^a-z0-9]"), "").ifEmpty { "bin" }
        val name = "img_${UUID.randomUUID().toString().replace("-", "").take(12)}.$safeExt"
        File(mediaDir, name).writeBytes(bytes)
        return name
    }

    override fun close() {
        sessionDir.deleteRecursively()
    }

    companion object {
        fun sweepStale(baseCacheDir: File) {
            baseCacheDir.listFiles()?.forEach { child ->
                if (child.isDirectory && child.name.startsWith("doc_")) {
                    child.deleteRecursively()
                }
            }
        }
    }
}

class FileTooLargeException(message: String) : Exception(message)
