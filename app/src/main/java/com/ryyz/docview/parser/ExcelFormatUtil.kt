package com.ryyz.docview.parser

import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong

object ExcelFormatUtil {
    private val BUILTIN_FORMATS = mapOf(
        0 to "General",
        1 to "0",
        2 to "0.00",
        3 to "#,##0",
        4 to "#,##0.00",
        9 to "0%",
        10 to "0.00%",
        11 to "0.00E+00",
        14 to "dd/MM/yyyy",
        15 to "dd-MMM-yy",
        16 to "dd-MMM",
        17 to "MMM-yy",
        18 to "h:mm a",
        19 to "h:mm:ss a",
        20 to "HH:mm",
        21 to "HH:mm:ss",
        22 to "dd/MM/yyyy HH:mm",
        37 to "#,##0;(#,##0)",
        38 to "#,##0;(#,##0)",
        39 to "#,##0.00;(#,##0.00)",
        40 to "#,##0.00;(#,##0.00)",
        45 to "mm:ss",
        46 to "[h]:mm:ss",
        47 to "mm:ss.0",
        49 to "@"
    )

    fun formatNumeric(raw: String, numFmtId: Int, customFormat: String?, date1904: Boolean): String {
        val value = raw.toDoubleOrNull() ?: return raw
        val fmt = (customFormat ?: BUILTIN_FORMATS[numFmtId] ?: "General").trim()
        if (fmt == "General" || fmt == "@") {
            return formatGeneral(value)
        }
        if (isDateFormat(numFmtId, fmt)) {
            return formatExcelDate(value, fmt, date1904)
        }
        val firstSection = fmt.split(';').firstOrNull().orEmpty()
        if (firstSection.contains('%')) {
            val decimals = countDecimals(firstSection)
            return DecimalFormat(buildPattern(false, decimals), DecimalFormatSymbols.getInstance(Locale.US))
                .format(value * 100.0) + "%"
        }
        if (firstSection.contains("E+", ignoreCase = true)) {
            return String.format(Locale.US, "%.2E", value)
        }
        val hasGrouping = firstSection.contains(',')
        val decimals = countDecimals(firstSection)
        val currency = extractCurrency(firstSection)
        val formatted = DecimalFormat(buildPattern(hasGrouping, decimals), DecimalFormatSymbols.getInstance(Locale.US))
            .format(value)
        return if (currency.isNotEmpty()) {
            if (value < 0) "-$currency${formatted.removePrefix("-")}" else "$currency$formatted"
        } else {
            formatted
        }
    }

    fun formatGeneral(v: Double): String {
        if (v.isNaN() || v.isInfinite()) return v.toString()
        if (v == floor(v) && abs(v) < 1e12) {
            return v.roundToLong().toString()
        }
        val df = DecimalFormat("0.##########", DecimalFormatSymbols.getInstance(Locale.US))
        return df.format(v)
    }

    fun isDateFormat(numFmtId: Int, fmt: String): Boolean {
        if (numFmtId in 14..22 || numFmtId in 45..47) return true
        val cleaned = fmt.replace(Regex("\"[^\"]*\""), "")
            .replace(Regex("\\[[^\\]]*\\]"), "")
            .replace(Regex("\\\\."), "")
            .lowercase()
        return cleaned.contains('y') || cleaned.contains('d') || cleaned.contains("h:") || cleaned.contains(":m")
    }

    private fun formatExcelDate(serial: Double, fmt: String, date1904: Boolean): String {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.clear()
        if (date1904) {
            cal.set(1904, Calendar.JANUARY, 1, 0, 0, 0)
        } else {
            // Excel 1900 leap-year bug: serial 1 = 1900-01-01, serial 60 = fictitious 1900-02-29
            cal.set(1899, Calendar.DECEMBER, 30, 0, 0, 0)
        }
        val wholeDays = floor(serial).toInt()
        val fracMs = ((serial - wholeDays) * 86_400_000.0).roundToLong()
        cal.add(Calendar.DAY_OF_YEAR, wholeDays)
        cal.add(Calendar.MILLISECOND, fracMs.toInt())

        val lower = fmt.lowercase()
        val pattern = when {
            lower.contains("h") && (lower.contains("y") || lower.contains("d")) -> "dd/MM/yyyy HH:mm"
            lower.contains("h") || lower.contains(":s") -> if (lower.contains("am/pm")) "h:mm a" else "HH:mm"
            lower.contains("mmm") && lower.contains("y") && !lower.contains("d") -> "MMM yy"
            lower.contains("mmm") -> "dd MMM yyyy"
            else -> "dd/MM/yyyy"
        }
        val sdf = SimpleDateFormat(pattern, Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(cal.time)
    }

    private fun countDecimals(section: String): Int {
        val dot = section.indexOf('.')
        if (dot < 0) return 0
        var count = 0
        for (i in dot + 1 until section.length) {
            val c = section[i]
            if (c == '0' || c == '#') count++ else break
        }
        return count.coerceAtMost(8)
    }

    private fun buildPattern(grouping: Boolean, decimals: Int): String {
        val intPart = if (grouping) "#,##0" else "0"
        return if (decimals > 0) intPart + "." + "0".repeat(decimals) else intPart
    }

    private fun extractCurrency(section: String): String {
        val quoted = Regex("\\[\\$([^\\]-]+)(?:-[^\\]]*)?\\]").find(section)?.groupValues?.get(1)
        if (!quoted.isNullOrBlank()) return quoted.trim() + " "
        val rp = Regex("\"([^\"]+)\"").find(section)?.groupValues?.get(1)
        if (rp != null && (rp.contains("Rp", ignoreCase = true) || rp.contains("$"))) return rp
        if (section.contains('$')) return "$"
        return ""
    }

    fun colIndexToName(col: Int): String {
        var c = col
        val sb = StringBuilder()
        while (c >= 0) {
            sb.append(('A' + (c % 26)))
            c = (c / 26) - 1
        }
        return sb.reverse().toString()
    }

    fun cellRefToCoords(ref: String): Pair<Int, Int>? {
        var col = 0
        var rowStart = 0
        for (i in ref.indices) {
            val ch = ref[i]
            if (ch in 'A'..'Z') {
                col = col * 26 + (ch - 'A' + 1)
                rowStart = i + 1
            } else if (ch in 'a'..'z') {
                col = col * 26 + (ch - 'a' + 1)
                rowStart = i + 1
            } else {
                break
            }
        }
        if (rowStart == 0 || rowStart >= ref.length) return null
        val row = ref.substring(rowStart).toIntOrNull() ?: return null
        return Pair(row - 1, col - 1)
    }
}
