package com.togger.dto

import com.togger.logentry.LogEntryStatus
import com.togger.task.TaskPriority
import enumeratum._

import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** A task is written with the step it is in; the milestone of the task is the milestone of that step. */
case class CreateTaskReq(
  projectId: UUID,
  name: String,
  description: String,
  assignedTo: Option[UUID],
  createdBy: UUID,
  taskStatusId: UUID,
  createdAt: Instant,
  updatedAt: Instant,
  priority: TaskPriority = TaskPriority.Medium,
  milestoneStepId: Option[UUID] = None,
  startDate: LocalDate,
  dueDate: LocalDate,
  taskLabelIds: Seq[UUID] = Seq.empty
)

case class UpdateTaskReq1(
  id: UUID,
  projectId: UUID,
  name: String,
  description: String,
  assignedTo: Option[UUID],
  createdBy: UUID,
  taskStatusId: UUID,
  createdAt: Instant,
  updatedAt: Instant,
  priority: TaskPriority = TaskPriority.Medium,
  milestoneStepId: Option[UUID] = None,
  startDate: Option[LocalDate] = None,
  dueDate: Option[LocalDate] = None,
  endDate: Option[LocalDate] = None,
  taskLabelIds: Seq[UUID] = Seq.empty,
  archived: Boolean = false
)

/** `milestone` is derived from the step of the task and is empty when the task has no step. */
case class FindTaskResp1(
  id: UUID,
  projectId: UUID,
  name: String,
  description: String,
  assignedTo: Option[UUID],
  createdBy: UUID,
  taskStatusId: UUID,
  createdAt: Instant,
  updatedAt: Instant,
  latestVersion: UUID,
  priority: TaskPriority = TaskPriority.Medium,
  milestone: Option[UUID] = None,
  milestoneStepId: Option[UUID] = None,
  startDate: LocalDate,
  dueDate: LocalDate,
  endDate: Option[LocalDate] = None,
  taskLabelIds: Seq[UUID] = Seq.empty,
  archived: Boolean = false
)

case class FindTaskRespFull(
  id: UUID,
  projectId: UUID,
  name: String,
  description: String,
  assignedTo: Option[SearchAccountDto],
  createdBy: SearchAccountDto,
  closedBy: Option[SearchAccountDto],
  taskStatus: FindTaskStatusResp,
  priority: TaskPriority,
  createdAt: Instant,
  updatedAt: Instant,
  latestVersion: UUID,
  logEntries: Seq[LogEntryDto],
  links: Seq[FindLinkResp],
  milestone: Option[UUID] = None,
  milestoneStepId: Option[UUID] = None,
  startDate: LocalDate,
  dueDate: LocalDate,
  endDate: Option[LocalDate] = None,
  taskLabels: Seq[FindTaskLabelResp] = Seq.empty,
  archived: Boolean = false
)

case class TaskVersionDto(
  version: UUID,
  taskId: UUID,
  name: String,
  description: String,
  assignedTo: Option[UUID],
  closedBy: Option[UUID],
  taskStatusId: UUID,
  createdAt: Instant,
  updatedAt: Instant,
  priority: TaskPriority = TaskPriority.Medium,
  milestone: Option[UUID] = None,
  milestoneStepId: Option[UUID] = None,
  startDate: LocalDate,
  dueDate: LocalDate,
  endDate: Option[LocalDate] = None
)

case class CreateLinkReq(name: String, url: String)
case class UpdateLinkReq(id: UUID, name: String, url: String)

case class CreateTaskAndLinksReq(task: CreateTaskReq, links: Seq[CreateLinkReq])

/** Tasks created together, in list order, all or nothing. */
case class CreateTasksBulkReq(tasks: Seq[CreateTaskAndLinksReq])

case class UpdateTaskReq(
  task: UpdateTaskReq1,
  linksForUpdate: Seq[UpdateLinkReq],
  linksToCreate: Seq[CreateLinkReq],
  linksToDelete: Seq[UUID]
)

case class FindLinkResp(
  id: UUID,
  taskId: UUID,
  createdAt: Instant,
  latestVersion: UUID,
  name: String,
  url: String,
  updatedAt: Instant
)
case class LinkVersionDto(
  version: UUID,
  linkId: UUID,
  name: String,
  url: String,
  createdAt: Instant,
  updatedAt: Instant
)
case class FindTaskResp(task: FindTaskResp1, links: Seq[FindLinkResp], logEntries: Seq[LogEntryDto])

case class LogEntryDto(
  id: UUID,
  taskId: UUID,
  createdBy: UUID,
  createdAt: Instant,
  latestVersion: UUID,
  text: String,
  status: LogEntryStatus,
  updatedAt: Instant,
  logDate: LocalDate,
  createdByName: String = ""
)

/** The same log entry for every day from `from` to `to` (both inclusive), created together. */
case class CreateLogEntriesBulkReq(
  taskId: UUID,
  text: String,
  status: LogEntryStatus,
  from: LocalDate,
  to: LocalDate,
  skipNonWorkingDays: Boolean
)

sealed trait SkipReason extends EnumEntry

object SkipReason extends Enum[SkipReason] {
  override def values: IndexedSeq[SkipReason] = findValues

  case object AlreadyHasEntry extends SkipReason
  case object NonWorkingDay extends SkipReason
  case object OutsideTaskRange extends SkipReason
}

case class SkippedLogDay(date: LocalDate, reason: SkipReason)

case class CreateLogEntriesBulkResp(created: List[LogEntryDto], skipped: List[SkippedLogDay])

case class LogEntryVersionDto(
  version: UUID,
  logEntryId: UUID,
  text: String,
  status: LogEntryStatus,
  createdBy: UUID,
  createdAt: Instant,
  updatedAt: Instant
)

case class CreateTaskStatusReq(projectId: UUID, name: String, description: String, emoji: String)
case class CreateTaskStatusResp(id: UUID, projectId: UUID, name: String, description: String, emoji: String)
case class FindTaskStatusResp(id: UUID, projectId: UUID, name: String, description: String, emoji: String)
case class UpdateTaskStatusResp(id: UUID, projectId: UUID, name: String, description: String, emoji: String)

case class CreateTaskLabelReq(projectId: UUID, name: String, description: String, emoji: String)
case class CreateTaskLabelResp(id: UUID, projectId: UUID, name: String, description: String, emoji: String)
case class FindTaskLabelResp(id: UUID, projectId: UUID, name: String, description: String, emoji: String)
case class UpdateTaskLabelResp(id: UUID, projectId: UUID, name: String, description: String, emoji: String)
