package com.subfay.sdk

import java.util.Calendar
import java.util.Date
import java.util.TimeZone

/**
 * Reads the API's dates: ISO 8601 with up to 7 fraction digits (.NET), with or
 * without a zone (none means UTC). java.time needs API 26, so this is by hand.
 */
internal object SubfayDates {
    private val pattern = Regex(
        """^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2})(?::(\d{2})(?:\.(\d+))?)?(Z|[+-]\d{2}:?\d{2})?$""")

    fun parse(raw: String?): Date? {
        if (raw.isNullOrBlank()) return null
        val m = pattern.matchEntire(raw.trim()) ?: return null
        val g = m.groupValues
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.clear()
        cal.set(g[1].toInt(), g[2].toInt() - 1, g[3].toInt(), g[4].toInt(), g[5].toInt(), g[6].ifEmpty { "0" }.toInt())
        val millis = g[7].take(3).padEnd(3, '0').toIntOrNull() ?: 0
        var time = cal.timeInMillis + millis
        val zone = g[8]
        if (zone.isNotEmpty() && zone != "Z") {
            val sign = if (zone[0] == '-') -1 else 1
            val digits = zone.substring(1).replace(":", "")
            val offset = (digits.substring(0, 2).toInt() * 60 + digits.substring(2, 4).toInt()) * 60_000L
            time -= sign * offset
        }
        return Date(time)
    }

    fun format(date: Date): String {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.time = date
        return String.format(
            java.util.Locale.ROOT, "%04d-%02d-%02dT%02d:%02d:%02d.%03dZ",
            cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH),
            cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), cal.get(Calendar.SECOND), cal.get(Calendar.MILLISECOND))
    }
}
