package app.amethyst.ui

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Cached localized date and time formats. Building a [DateTimeFormatter] per row and
 * recomposition is expensive; the formatters themselves are immutable and thread-safe.
 */
object TimeFormats {

    private val dateTimes = ConcurrentHashMap<Locale, DateTimeFormatter>()
    private val dates = ConcurrentHashMap<Locale, DateTimeFormatter>()
    private val timestamps = ConcurrentHashMap<ZoneId, DateTimeFormatter>()

    /** "Jan 1, 2027, 12:30 PM" in the phone's locale and time zone. */
    fun dateTime(millis: Long): String {
        val locale = Locale.getDefault()
        val formatter = dateTimes[locale] ?: DateTimeFormatter
            .ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withLocale(locale)
            .also { dateTimes[locale] = it }
        return formatter.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))
    }

    /** "Jan 1, 2027" in the phone's locale. */
    fun date(epochDay: Long): String {
        val locale = Locale.getDefault()
        val formatter = dates[locale] ?: DateTimeFormatter
            .ofLocalizedDate(FormatStyle.MEDIUM)
            .withLocale(locale)
            .also { dates[locale] = it }
        return formatter.format(LocalDate.ofEpochDay(epochDay))
    }

    /** "2027-01-01 12:30:00" in the phone's time zone. */
    fun timestamp(millis: Long): String {
        val zone = ZoneId.systemDefault()
        val formatter = timestamps[zone] ?: DateTimeFormatter
            .ofPattern("yyyy-MM-dd HH:mm:ss") // English: a format
            .withZone(zone)
            .also { timestamps[zone] = it }
        return formatter.format(Instant.ofEpochMilli(millis))
    }
}
