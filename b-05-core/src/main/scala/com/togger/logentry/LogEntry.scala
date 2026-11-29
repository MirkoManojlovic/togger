package com.togger.logentry

import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** `createdAt` is when the entry was written, `logDate` the day it is for. `logDate` stays the last field: the
  * repository maps the columns of `log_entry` by position.
  */
case class LogEntry(
  id: UUID,
  taskId: UUID,
  createdBy: UUID,
  createdAt: Instant,
  logDate: LocalDate
)

case class LogEntryVersion(
  version: UUID,
  logEntryId: UUID,
  text: String,
  status: LogEntryStatus,
  createdBy: UUID,
  createdAt: Instant,
  updatedAt: Instant
) {

  def withNewContent(text: String, status: LogEntryStatus): LogEntryVersion =
    this.copy(text = text, status = status)

}

case class LogEntryWithOneVersion(logEntry: LogEntry, version: LogEntryVersion)
case class LogEntryWithVersions(logEntry: LogEntry, versions: Seq[LogEntryVersion]) {
  lazy val latestVersion: LogEntryVersion = versions.head
}

/** The entries a bulk create made and the days it skipped. */
case class BulkLogEntriesResult(created: List[LogEntryWithOneVersion], skipped: List[com.togger.dto.SkippedLogDay])

/** What a bulk create needs besides the request: the work days of the task's project and the task's date range. */
case class BulkPlanning(
  workDays: Set[java.time.DayOfWeek],
  taskStart: java.time.LocalDate,
  taskEnd: Option[java.time.LocalDate]
)
