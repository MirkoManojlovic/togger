package com.togger.ui.task

import com.togger.ui.task.TgDateFormat.AmericanMonthName
import com.togger.ui.task.TgDateFormat.DayOnlyFormat
import com.togger.ui.task.TgDateFormat.LogEntryFormat
import com.togger.ui.task.TgDateFormat.MonthNameFormat
import com.togger.ui.task.TgDateFormat.YearMonthDayTimeFormat
import enumeratum.Enum
import enumeratum.EnumEntry

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

class TgDateFormater {
  def asAmericanDate(date: LocalDate): String =
    AmericanMonthName.formater.format(date)

  /** `Nov 29, 2026 4:49 PM`; the 12 hour clock is spelled out because the AM/PM pattern depends on the locale data. */
  def asAmericanDateTime(dateTime: LocalDateTime): String = {
    val hour12 = Some(dateTime.getHour % 12).filter(_ != 0).getOrElse(12)
    val period = if (dateTime.getHour < 12) "AM" else "PM"
    f"${AmericanMonthName.formater.format(dateTime)} $hour12%d:${dateTime.getMinute}%02d $period"
  }

  def asAmericanDateWithDayAbrv(date: LocalDate): String =
    s"${AmericanMonthName.formater.format(date)} | ${dayOfWeekAbbrev(date)}"

  def asStartDate(date: LocalDate): String = s"${DateEmoji.Start} ${asAmericanDateWithDayAbrv(date)}"

  def asDueDate(date: LocalDate): String = s"${DateEmoji.Due} ${asAmericanDateWithDayAbrv(date)}"

  def asEndDate(date: LocalDate): String = s"${DateEmoji.End} ${asAmericanDateWithDayAbrv(date)}"

  def dayAndMonth(date: LocalDate): String =
    LogEntryFormat.formater.format(date)

  def dayOfWeekAbbrev(date: LocalDate): String =
    date.getDayOfWeek.name().toLowerCase.capitalize.take(3)

  def dayOnly(date: LocalDate): String =
    DayOnlyFormat.formater.format(date)

  def monthName(date: LocalDate): String =
    MonthNameFormat.formater.format(date)

  def yearMonthDayTimeFormat(instant: Instant): String =
    YearMonthDayTimeFormat.formater.format(
      instant.atOffset(ZoneOffset.UTC)
    ) // When converting from instant an error is thrown
}

/** The emoji that marks a start, due and end date in the date badges. */
object DateEmoji {
  val Start = "🗓️"
  val Due = "🎯"
  val End = "✅"
  val Duration = "⏱️"
  val DaysLeft = "⏳"
}

sealed abstract class TgDateFormat(val formater: DateTimeFormatter) extends EnumEntry

object TgDateFormat extends Enum[TgDateFormat] {

  override def values: IndexedSeq[TgDateFormat] = findValues

  case object AmericanMonthName extends TgDateFormat(DateTimeFormatter.ofPattern("MMM d, yyyy"))

//  case object LogEntryFormat extends TgDateFormat(DateTimeFormatter.ofPattern("dd-MMM-Y"))
  case object LogEntryFormat extends TgDateFormat(DateTimeFormatter.ofPattern("dd MMM"))

  case object YearMonthDayTimeFormat extends TgDateFormat(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))

  case object DayOnlyFormat extends TgDateFormat(DateTimeFormatter.ofPattern("dd"))

  case object MonthNameFormat extends TgDateFormat(DateTimeFormatter.ofPattern("MMMM"))

}
