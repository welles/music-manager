package dev.welles.musicmanager.feature.admin

import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val german = Locale.GERMANY
private val clock = DateTimeFormatter.ofPattern("HH:mm", german)
private val day = DateTimeFormatter.ofPattern("d.M.", german)
private val dayYear = DateTimeFormatter.ofPattern("d.M.yyyy", german)

private fun local(iso: String) = runCatching { OffsetDateTime.parse(iso).atZoneSameInstant(ZoneId.systemDefault()) }.getOrNull()

/** "14:03" today, "gestern 14:03", "28.11. 14:03", with the year when it is not this year. */
internal fun formatTime(iso: String): String {
    val t = local(iso) ?: return iso
    val today = LocalDate.now()
    val date = t.toLocalDate()
    val prefix = when {
        date == today -> ""
        date == today.minusDays(1) -> "gestern "
        date.year == today.year -> "${t.format(day)} "
        else -> "${t.format(dayYear)} "
    }
    return prefix + t.format(clock)
}

internal fun formatClock(iso: String): String = local(iso)?.format(clock) ?: iso

/** "seit 3. März 2026". */
internal fun formatSince(iso: String): String =
    local(iso)?.format(DateTimeFormatter.ofPattern("d. MMMM yyyy", german)) ?: iso

/** Listening time: "3 h 20 min", "45 min", "2 Tage 4 h". */
internal fun formatListening(seconds: Long): String {
    val minutes = seconds / 60
    val hours = minutes / 60
    val days = hours / 24
    return when {
        days >= 2 -> "$days Tage ${hours % 24} h"
        hours >= 1 -> "$hours h ${minutes % 60} min"
        else -> "$minutes min"
    }
}
