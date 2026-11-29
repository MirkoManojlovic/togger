package com.togger.logentry

import com.togger.dto.SkipReason
import com.togger.dto.SkippedLogDay

import java.time.DayOfWeek
import java.time.LocalDate

/** The days of a bulk log entry create: which get an entry and which are skipped. Shared by backend and preview. */
object LogEntryDays {

  /** The longest range (in days, both ends counted) a bulk create accepts. */
  val MaxRangeDays: Int = 366

  case class Plan(toCreate: List[LocalDate], skipped: List[SkippedLogDay])

  def isValidRange(from: LocalDate, to: LocalDate): Boolean = !to.isBefore(from)

  def rangeLength(from: LocalDate, to: LocalDate): Long = java.time.temporal.ChronoUnit.DAYS.between(from, to) + 1

  /** Days from `from` to `to`, oldest first; a skipped day has exactly one reason (non-working, outside, taken). */
  def plan(
    from: LocalDate,
    to: LocalDate,
    skipNonWorkingDays: Boolean,
    workDays: Set[DayOfWeek],
    taskStart: LocalDate,
    taskEnd: LocalDate,
    takenDates: Set[LocalDate]
  ): Plan = {
    val days = Iterator.iterate(from)(_.plusDays(1)).takeWhile(!_.isAfter(to)).toList
    val (skipped, toCreate) = days.partitionMap { day =>
      skipReason(day, skipNonWorkingDays, workDays, taskStart, taskEnd, takenDates)
        .map(reason => SkippedLogDay(day, reason))
        .toLeft(day)
    }
    Plan(toCreate, skipped)
  }

  private def skipReason(
    day: LocalDate,
    skipNonWorkingDays: Boolean,
    workDays: Set[DayOfWeek],
    taskStart: LocalDate,
    taskEnd: LocalDate,
    takenDates: Set[LocalDate]
  ): Option[SkipReason] =
    if (skipNonWorkingDays && !workDays.contains(day.getDayOfWeek)) Some(SkipReason.NonWorkingDay)
    else if (day.isBefore(taskStart) || day.isAfter(taskEnd)) Some(SkipReason.OutsideTaskRange)
    else if (takenDates.contains(day)) Some(SkipReason.AlreadyHasEntry)
    else None
}
