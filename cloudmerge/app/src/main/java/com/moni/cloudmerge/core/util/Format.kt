package com.moni.cloudmerge.core.util

import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow

object Format {
    fun bytes(value: Long, locale: Locale = Locale.getDefault()): String {
        if (value < 0) return "—"
        if (value == Long.MAX_VALUE) return "∞"
        if (value < 1024) return "$value B"
        val units = arrayOf("KB", "MB", "GB", "TB", "PB")
        val exp = (ln(value.toDouble()) / ln(1024.0)).toInt().coerceIn(1, units.size)
        val v = value / 1024.0.pow(exp)
        return String.format(locale, if (v >= 100) "%.0f %s" else "%.1f %s", v, units[exp - 1])
    }

    fun speed(bytesPerSecond: Long) = bytes(bytesPerSecond) + "/s"

    fun duration(seconds: Long?): String {
        if (seconds == null || seconds < 0) return "—"
        val h = seconds / 3600; val m = (seconds % 3600) / 60; val s = seconds % 60
        return when {
            h > 0 -> "%dh %02dm".format(h, m)
            m > 0 -> "%dm %02ds".format(m, s)
            else -> "${s}s"
        }
    }

    fun date(millis: Long): String =
        if (millis <= 0) "—" else DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(millis))

    fun percent(f: Float) = "${(abs(f) * 100).toInt()}%"
}
