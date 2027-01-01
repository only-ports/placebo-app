package io.github.onlyports.placebo.ui

import java.net.IDN
import java.text.DateFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date

actual fun longDate(time: Long): String = DateFormat.getDateInstance(DateFormat.LONG).format(Date(time))
actual fun longDate(day: String): String = LocalDate.parse(day).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG))
actual fun dateAndTime(time: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(time))
actual fun hourAndMinute(time: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(time))
actual fun decimal(value: Double, digits: Int): String = "%.${digits}f".format(value)
actual fun readable(site: String): String = IDN.toUnicode(site)
