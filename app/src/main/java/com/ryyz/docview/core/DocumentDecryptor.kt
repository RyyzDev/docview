package com.ryyz.docview.core

import org.apache.poi.hssf.record.crypto.Biff8EncryptionKey
import org.apache.poi.poifs.crypt.Decryptor as PoiDecryptor
import org.apache.poi.poifs.crypt.EncryptionInfo
import org.apache.poi.poifs.filesystem.POIFSFileSystem
import java.io.File

sealed class DecryptOutcome {
    data class Success(val file: File) : DecryptOutcome()
    data object WrongPassword : DecryptOutcome()
    data class Failed(val message: String) : DecryptOutcome()
}

object DocumentDecryptor {
    /**
     * Decrypts an OLE2-wrapped encrypted OOXML container (EncryptionInfo + EncryptedPackage).
     * Uses Apache POI core Decryptor (no poi-ooxml needed on POI 5.x).
     */
    fun decryptOoxml(encryptedFile: File, password: String, outputFile: File): DecryptOutcome {
        return try {
            POIFSFileSystem(encryptedFile, true).use { fs ->
                val info = EncryptionInfo(fs)
                val decryptor = PoiDecryptor.getInstance(info)
                if (!decryptor.verifyPassword(password)) {
                    return DecryptOutcome.WrongPassword
                }
                decryptor.getDataStream(fs).use { plain ->
                    var total = 0L
                    val buf = ByteArray(16 * 1024)
                    outputFile.outputStream().use { out ->
                        while (true) {
                            val r = plain.read(buf)
                            if (r <= 0) break
                            total += r
                            if (total > Limits.MAX_INPUT_FILE_BYTES) {
                                out.close()
                                outputFile.delete()
                                return DecryptOutcome.Failed("Decrypted file exceeds size limit")
                            }
                            out.write(buf, 0, r)
                        }
                    }
                }
            }
            DecryptOutcome.Success(outputFile)
        } catch (t: Throwable) {
            outputFile.delete()
            DecryptOutcome.Failed(t.message ?: t.javaClass.simpleName)
        }
    }

    fun <T> withLegacyPassword(password: String?, block: () -> T): T {
        Biff8EncryptionKey.setCurrentUserPassword(password)
        return try {
            block()
        } finally {
            Biff8EncryptionKey.setCurrentUserPassword(null)
        }
    }
}
