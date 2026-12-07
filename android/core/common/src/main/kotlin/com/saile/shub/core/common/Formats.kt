package com.saile.shub.core.common

import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Formatação padronizada (pt-BR) usada em todo o app. */
object Formats {
    val PT_BR: Locale = Locale.forLanguageTag("pt-BR")
    private val dateTime = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm", PT_BR)

    fun bytes(value: Long): String {
        if (value <= 0) return "0 MB"
        val mb = value / (1024.0 * 1024.0)
        return when {
            mb >= 1024 -> String.format(PT_BR, "%.2f GB", mb / 1024)
            mb >= 1 -> String.format(PT_BR, "%.1f MB", mb)
            else -> String.format(PT_BR, "%.0f KB", value / 1024.0)
        }
    }

    fun integer(value: Long): String = NumberFormat.getIntegerInstance(PT_BR).format(value)

    fun dateTime(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        dateTime.format(Instant.ofEpochMilli(epochMs).atZone(zone))

    /** Distância legível: "850 m", "12,4 km". */
    fun distance(meters: Double): String = when {
        meters < 1000 -> String.format(PT_BR, "%.0f m", meters)
        meters < 100_000 -> String.format(PT_BR, "%.1f km", meters / 1000)
        else -> String.format(PT_BR, "%.0f km", meters / 1000)
    }
}
