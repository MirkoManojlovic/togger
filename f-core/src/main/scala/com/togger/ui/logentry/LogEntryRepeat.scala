package com.togger.ui.logentry

import com.togger.dto.CreateLogEntriesBulkResp
import com.togger.dto.SkipReason
import com.togger.logentry.LogEntryDays

import java.time.DayOfWeek
import java.time.LocalDate
import scala.util.Try

/** The "repeat for more days" part of a new log entry: the days it covers and the texts about them. */
object LogEntryRepeat {

  /** The end of the repeat range, only when it lies after the entry's own day (otherwise it is a single entry). */
  def repeatUntil(raw: String, logDate: LocalDate): Option[LocalDate] =
    Try(LocalDate.parse(raw)).toOption.filter(_.isAfter(logDate))

  def plan(
    logDate: LocalDate,
    until: LocalDate,
    skipNonWorkingDays: Boolean,
    workDays: Set[DayOfWeek],
    taskStart: LocalDate,
    taskEnd: Option[LocalDate],
    takenDates: Set[LocalDate]
  ): LogEntryDays.Plan =
    LogEntryDays.plan(
      logDate,
      until,
      skipNonWorkingDays,
      workDays,
      taskStart,
      taskEnd.getOrElse(LocalDate.MAX),
      takenDates
    )

  /** What the form tells before saving. */
  def previewText(plan: LogEntryDays.Plan, rangeLength: Long): String =
    if (rangeLength > LogEntryDays.MaxRangeDays) s"The range is longer than ${LogEntryDays.MaxRangeDays} days"
    else {
      val skipped = if (plan.skipped.isEmpty) "" else s", ${plan.skipped.size} skipped"
      s"${count(plan.toCreate.size)} will be created$skipped"
    }

  /** The toast after the save: how many were saved and how many days were skipped, and why. */
  def resultMessage(resp: CreateLogEntriesBulkResp): String = {
    val saved = s"${count(resp.created.size)} saved"
    val reasons = resp.skipped.groupBy(_.reason).toList.sortBy(_._1.entryName).map { case (reason, days) =>
      s"${days.size} ${reasonText(reason)}"
    }
    if (reasons.isEmpty) saved else s"$saved. Skipped: ${reasons.mkString(", ")}"
  }

  private def count(n: Int): String = if (n == 1) "1 log entry" else s"$n log entries"

  private def reasonText(reason: SkipReason): String = reason match {
    case SkipReason.AlreadyHasEntry  => "already had an entry"
    case SkipReason.NonWorkingDay    => "not a work day"
    case SkipReason.OutsideTaskRange => "outside the task"
  }
}
