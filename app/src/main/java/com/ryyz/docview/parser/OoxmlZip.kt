package com.ryyz.docview.parser

import com.ryyz.docview.core.Limits
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

class OoxmlZip(file: File) : Closeable {
    private val zip = ZipFile(file)
    private val entriesByLowerName: Map<String, ZipEntry>
    private var totalReadBytes = 0L

    init {
        val map = LinkedHashMap<String, ZipEntry>()
        val en = zip.entries()
        var count = 0
        while (en.hasMoreElements()) {
            val e = en.nextElement()
            count++
            if (count > Limits.MAX_ZIP_ENTRIES) {
                zip.close()
                throw IllegalStateException("ZIP contains too many entries ($count)")
            }
            val clean = normalizePath(e.name)
            if (clean != null && !e.isDirectory) {
                map[clean.lowercase()] = e
            }
        }
        entriesByLowerName = map
    }

    fun hasEntry(path: String): Boolean {
        val norm = normalizePath(path) ?: return false
        return entriesByLowerName.containsKey(norm.lowercase())
    }

    fun listEntries(prefix: String): List<String> {
        val p = normalizePath(prefix)?.lowercase().orEmpty()
        return entriesByLowerName.values
            .map { normalizePath(it.name)!! }
            .filter { it.lowercase().startsWith(p) }
            .sorted()
    }

    fun readBytes(path: String, maxBytes: Long = Limits.MAX_ZIP_ENTRY_BYTES): ByteArray? {
        val norm = normalizePath(path) ?: return null
        val entry = entriesByLowerName[norm.lowercase()] ?: return null
        val declaredComp = entry.compressedSize
        return zip.getInputStream(entry).use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var entryTotal = 0L
            while (true) {
                val r = input.read(buf)
                if (r <= 0) break
                entryTotal += r
                totalReadBytes += r
                if (entryTotal > maxBytes) {
                    throw IllegalStateException("ZIP entry too large: $norm")
                }
                if (totalReadBytes > Limits.MAX_ZIP_TOTAL_BYTES) {
                    throw IllegalStateException("ZIP exceeds maximum decompressed size")
                }
                if (declaredComp > 1024L && entryTotal > 1024L * 1024L && entryTotal / declaredComp > Limits.MAX_ZIP_RATIO) {
                    throw IllegalStateException("ZIP compression ratio exceeded")
                }
                out.write(buf, 0, r)
            }
            out.toByteArray()
        }
    }

    fun parseXml(path: String): XmlPullParser? {
        val bytes = readBytes(path) ?: return null
        return newPullParser(ByteArrayInputStream(bytes))
    }

    fun readRels(relsPath: String): Map<String, OoxmlRel> {
        val parser = parseXml(relsPath) ?: return emptyMap()
        val result = HashMap<String, OoxmlRel>()
        val baseDir = relsPath.substringBeforeLast("/_rels/", "").let {
            if (it.isEmpty()) "" else "$it/"
        }
        while (true) {
            val ev = parser.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.START_TAG && parser.localTag() == "Relationship") {
                val id = parser.attr("Id") ?: continue
                val rawTarget = parser.attr("Target") ?: continue
                val type = parser.attr("Type").orEmpty()
                val mode = parser.attr("TargetMode").orEmpty()
                val target = if (mode.equals("External", ignoreCase = true)) {
                    rawTarget
                } else {
                    resolveTarget(baseDir, rawTarget) ?: continue
                }
                result[id] = OoxmlRel(id, target, type, mode.equals("External", ignoreCase = true))
            }
        }
        return result
    }

    override fun close() {
        runCatching { zip.close() }
    }

    companion object {
        fun newPullParser(input: InputStream): XmlPullParser {
            val factory = XmlPullParserFactory.newInstance()
            factory.isNamespaceAware = false
            val parser = factory.newPullParser()
            runCatching { parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
            runCatching { parser.setFeature(XmlPullParser.FEATURE_VALIDATION, false) }
            parser.setInput(input, "UTF-8")
            return parser
        }

        fun normalizePath(raw: String): String? {
            val slash = raw.replace('\\', '/').trimStart('/')
            val parts = ArrayList<String>()
            for (seg in slash.split('/')) {
                when (seg) {
                    "", "." -> Unit
                    ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.lastIndex)
                    else -> parts.add(seg)
                }
            }
            return if (parts.isEmpty()) null else parts.joinToString("/")
        }

        fun resolveTarget(baseDir: String, target: String): String? {
            val clean = target.replace('\\', '/')
            return if (clean.startsWith("/")) {
                normalizePath(clean)
            } else {
                normalizePath(baseDir + clean)
            }
        }
    }
}

data class OoxmlRel(
    val id: String,
    val target: String,
    val type: String,
    val external: Boolean
)

fun XmlPullParser.localTag(): String {
    val n = name ?: return ""
    val idx = n.indexOf(':')
    return if (idx >= 0) n.substring(idx + 1) else n
}

fun XmlPullParser.attr(target: String): String? {
    var prefixed: String? = null
    for (i in 0 until attributeCount) {
        val n = getAttributeName(i) ?: continue
        if (n == target) return getAttributeValue(i)
        if (prefixed == null && n.endsWith(":$target")) {
            prefixed = getAttributeValue(i)
        }
    }
    return prefixed
}

fun XmlPullParser.rId(): String? {
    for (i in 0 until attributeCount) {
        val n = getAttributeName(i) ?: continue
        if (n == "r:id" || n.endsWith(":id")) {
            return getAttributeValue(i)
        }
    }
    return attr("id")
}

fun XmlPullParser.skipSubtree() {
    if (eventType != XmlPullParser.START_TAG) return
    var depth = 1
    while (depth > 0) {
        when (next()) {
            XmlPullParser.START_TAG -> depth++
            XmlPullParser.END_TAG -> depth--
            XmlPullParser.END_DOCUMENT -> return
        }
    }
}

object ColorUtil {
    private val NAMED = mapOf(
        "black" to 0xFF000000.toInt(),
        "white" to 0xFFFFFFFF.toInt(),
        "red" to 0xFFFF0000.toInt(),
        "green" to 0xFF008000.toInt(),
        "blue" to 0xFF0000FF.toInt(),
        "yellow" to 0xFFFFFF00.toInt(),
        "cyan" to 0xFF00FFFF.toInt(),
        "magenta" to 0xFFFF00FF.toInt(),
        "darkgray" to 0xFFA9A9A9.toInt(),
        "darkgrey" to 0xFFA9A9A9.toInt(),
        "lightgray" to 0xFFD3D3D3.toInt(),
        "lightgrey" to 0xFFD3D3D3.toInt(),
        "gray" to 0xFF808080.toInt(),
        "grey" to 0xFF808080.toInt(),
        "darkblue" to 0xFF00008B.toInt(),
        "darkcyan" to 0xFF008B8B.toInt(),
        "darkgreen" to 0xFF006400.toInt(),
        "darkmagenta" to 0xFF8B008B.toInt(),
        "darkred" to 0xFF8B0000.toInt(),
        "darkyellow" to 0xFF808000.toInt()
    )

    fun parseHex(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val s = raw.trim().removePrefix("#").lowercase()
        if (s == "auto") return null
        NAMED[s]?.let { return it }
        return when (s.length) {
            6 -> s.toLongOrNull(16)?.let { (0xFF000000L or it).toInt() }
            8 -> s.toLongOrNull(16)?.toInt()
            else -> null
        }
    }

    fun toCssHex(argb: Int): String = String.format("#%06X", argb and 0xFFFFFF)

    fun applyTint(argb: Int, tintPercent: Double): Int {
        // OOXML tint/shade: >0 toward white (1-tint), <0 toward black (1+tint)
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        fun adj(c: Int): Int {
            val v = if (tintPercent >= 0) {
                c + (255 - c) * tintPercent
            } else {
                c * (1.0 + tintPercent)
            }
            return v.toInt().coerceIn(0, 255)
        }
        return (argb and 0xFF000000.toInt()) or (adj(r) shl 16) or (adj(g) shl 8) or adj(b)
    }
}

fun escapeHtml(text: String): String {
    val sb = StringBuilder(text.length + 16)
    for (ch in text) {
        when (ch) {
            '&' -> sb.append("&amp;")
            '<' -> sb.append("&lt;")
            '>' -> sb.append("&gt;")
            '"' -> sb.append("&quot;")
            '\'' -> sb.append("&#39;")
            else -> sb.append(ch)
        }
    }
    return sb.toString()
}

fun parseThemeColors(zip: OoxmlZip, path: String): Map<String, Int> {
    val parser = zip.parseXml(path) ?: return defaultThemeColors()
    val colors = HashMap(defaultThemeColors())
    var inScheme = false
    var currentSlot: String? = null
    while (true) {
        when (parser.next()) {
            XmlPullParser.END_DOCUMENT -> break
            XmlPullParser.START_TAG -> {
                val tag = parser.localTag()
                if (tag == "clrScheme") {
                    inScheme = true
                } else if (inScheme && currentSlot == null && tag in THEME_SLOTS) {
                    currentSlot = tag
                } else if (currentSlot != null) {
                    val v = when (tag) {
                        "srgbClr" -> ColorUtil.parseHex(parser.attr("val"))
                        "sysClr" -> ColorUtil.parseHex(parser.attr("lastClr")) ?: ColorUtil.parseHex(parser.attr("val"))
                        else -> null
                    }
                    if (v != null) colors[currentSlot] = v
                }
            }
            XmlPullParser.END_TAG -> {
                val tag = parser.localTag()
                if (tag == "clrScheme") inScheme = false
                if (tag == currentSlot) currentSlot = null
            }
        }
    }
    // OOXML aliases
    colors["tx1"] = colors["dk1"] ?: 0xFF000000.toInt()
    colors["bg1"] = colors["lt1"] ?: 0xFFFFFFFF.toInt()
    colors["tx2"] = colors["dk2"] ?: 0xFF1F497D.toInt()
    colors["bg2"] = colors["lt2"] ?: 0xFFEEECE1.toInt()
    return colors
}

private val THEME_SLOTS = setOf(
    "dk1", "lt1", "dk2", "lt2",
    "accent1", "accent2", "accent3", "accent4", "accent5", "accent6",
    "hlink", "folHlink"
)

fun defaultThemeColors(): Map<String, Int> = mapOf(
    "dk1" to 0xFF000000.toInt(),
    "lt1" to 0xFFFFFFFF.toInt(),
    "dk2" to 0xFF1F497D.toInt(),
    "lt2" to 0xFFEEECE1.toInt(),
    "accent1" to 0xFF4F81BD.toInt(),
    "accent2" to 0xFFC0504D.toInt(),
    "accent3" to 0xFF9BBB59.toInt(),
    "accent4" to 0xFF8064A2.toInt(),
    "accent5" to 0xFF4BACC6.toInt(),
    "accent6" to 0xFFF79646.toInt(),
    "hlink" to 0xFF0000FF.toInt(),
    "folHlink" to 0xFF800080.toInt(),
    "tx1" to 0xFF000000.toInt(),
    "bg1" to 0xFFFFFFFF.toInt(),
    "tx2" to 0xFF1F497D.toInt(),
    "bg2" to 0xFFEEECE1.toInt()
)

fun imageExtFromNameOrBytes(name: String?, bytes: ByteArray): String {
    val ext = name?.substringAfterLast('.', "")?.lowercase()
    if (ext in setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")) return ext!!
    if (bytes.size >= 4) {
        if (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte()) return "png"
        if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) return "jpg"
        if (bytes[0] == 0x47.toByte() && bytes[1] == 0x49.toByte()) return "gif"
        if (bytes[0] == 0x42.toByte() && bytes[1] == 0x4D.toByte()) return "bmp"
    }
    return "png"
}
