package com.togger.ui.logentry

import com.togger.dto.CreateLogEntriesBulkResp
import com.togger.dto.SkipReason

import java.time.LocalDate

/** The days picked for a new log entry, and the texts about them. */
object LogEntryMoreDays {

  /** The note under the editor: for how many days the entry is written. */
  def note(dates: Set[LocalDate]): String =
    if (dates.isEmpty) "No day picked"
    else if (dates.size == 1) "This log entry will be added to 1 day"
    else s"This log entry will be added to ${dates.size} days"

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
    case SkipReason.OutsideTaskRange => "outside the task"
  }
}
