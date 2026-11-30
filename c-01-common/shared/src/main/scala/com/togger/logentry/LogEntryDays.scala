package com.togger.logentry

import com.togger.dto.SkipReason
import com.togger.dto.SkippedLogDay

import java.time.LocalDate

/** The days of a bulk log entry create: which get an entry and which are skipped. Shared by backend and preview. */
object LogEntryDays {

  /** The most days a bulk create accepts. */
  val MaxDays: Int = 366

  case class Plan(toCreate: List[LocalDate], skipped: List[SkippedLogDay])

  /** The picked days, oldest first and without duplicates; a skipped day has exactly one reason. */
  def plan(
    dates: List[LocalDate],
    taskStart: LocalDate,
    taskEnd: LocalDate,
    takenDates: Set[LocalDate]
  ): Plan = {
    val (skipped, toCreate) = dates.distinct.sorted.partitionMap { day =>
      skipReason(day, taskStart, taskEnd, takenDates).map(reason => SkippedLogDay(day, reason)).toLeft(day)
    }
    Plan(toCreate, skipped)
  }

  private def skipReason(
    day: LocalDate,
    taskStart: LocalDate,
    taskEnd: LocalDate,
    takenDates: Set[LocalDate]
  ): Option[SkipReason] =
    if (day.isBefore(taskStart) || day.isAfter(taskEnd)) Some(SkipReason.OutsideTaskRange)
    else if (takenDates.contains(day)) Some(SkipReason.AlreadyHasEntry)
    else None
}
