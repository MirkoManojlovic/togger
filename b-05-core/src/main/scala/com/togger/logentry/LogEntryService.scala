package com.togger.logentry

import cats.effect.IO
import cats.implicits._
import com.togger.common.DbPageRequest
import com.togger.common.PaginatedResponse
import com.togger.common.TgClock
import com.togger.deletedentity.DeletedEntity
import com.togger.deletedentity.DeletedEntityRepo
import com.togger.deletedentity.DeletedEntityType
import com.togger.common.TgError
import com.togger.dto.LogEntryFilter
import com.togger.logentry.LogEntryError.CannotDeleteLastVersion
import com.togger.logentry.LogEntryError.CannotEditLatestVersion
import com.togger.logentry.LogEntryError.LogEntryAlreadyExistsForDay
import com.togger.logentry.LogEntryError.LogEntryError
import com.togger.logentry.LogEntryError.DateRangeTooLong
import com.togger.logentry.LogEntryError.InvalidDateRange
import com.togger.logentry.LogEntryError.LogEntryNotFound
import com.togger.logentry.LogEntryError.VersionNotFound
import com.togger.logging.TgLogging
import com.togger.task.TaskError.TaskNotFound
import com.togger.task.TaskRepo
import com.togger.util.SplunkMacro.sp
import doobie.ConnectionIO
import doobie.Transactor
import doobie.implicits._
import doobie.util.invariant.UnexpectedEnd

import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class LogEntryService(
  logEntryRepo: LogEntryRepo,
  logEntryVersionRepo: LogEntryVersionRepo,
  taskRepo: TaskRepo,
  deletedEntityRepo: DeletedEntityRepo,
  tgClock: TgClock,
  transactor: Transactor[IO]
) extends TgLogging {

  def createLogEntry(logEntry: LogEntry, firstVersion: LogEntryVersion): IO[LogEntryWithOneVersion] = {
    logger.info(s"Creating a ${sp(logEntry)}, with ${sp(firstVersion)}")
    (for {
      savedEntry <- logEntryRepo.insert(logEntry)
      savedVersion <- logEntryVersionRepo.insert(firstVersion.copy(logEntryId = savedEntry.id))
    } yield {
      logger.info(s"Log entry created successfully ${sp(savedEntry)} with ${sp(savedVersion)}")
      LogEntryWithOneVersion(savedEntry, savedVersion)
    }).transact(transactor)
  }

  /** Like [[createLogEntry]], but rejects a second log entry for the same task on the same log date. */
  def createLogEntryOncePerDay(
    logEntry: LogEntry,
    firstVersion: LogEntryVersion
  ): IO[Either[LogEntryError, LogEntryWithOneVersion]] =
    logEntryRepo
      .existsByTaskIdAndLogDate(logEntry.taskId, logEntry.logDate)
      .transact(transactor)
      .flatMap { exists =>
        if (exists) {
          logger.warn(s"Rejecting ${sp(logEntry)}: the task already has a log entry for that day")
          IO.pure(Left(LogEntryAlreadyExistsForDay))
        } else createLogEntry(logEntry, firstVersion).map(Right(_))
      }

  /** The same log entry for every day of the range in one transaction (all or nothing). Days that are not worked, lie
    * outside the task or already have an entry are skipped and reported, never overwritten.
    */
  def createLogEntriesBulk(
    taskId: UUID,
    from: LocalDate,
    to: LocalDate,
    skipNonWorkingDays: Boolean,
    text: String,
    status: LogEntryStatus,
    createdBy: UUID,
    now: Instant,
    planningOf: (UUID, UUID) => ConnectionIO[BulkPlanning]
  ): IO[Either[TgError, BulkLogEntriesResult]] =
    if (!LogEntryDays.isValidRange(from, to)) IO.pure(Left(InvalidDateRange))
    else if (LogEntryDays.rangeLength(from, to) > LogEntryDays.MaxRangeDays)
      IO.pure(Left(DateRangeTooLong(LogEntryDays.MaxRangeDays)))
    else {
      logger.info(s"Creating log entries of ${sp(taskId)} from ${sp(from)} to ${sp(to)}")
      (for {
        task <- taskRepo.findById(taskId)
        planning <- planningOf(taskId, task.projectId)
        taken <- logEntryRepo.findLogDatesByTaskIdBetween(taskId, from, to)
        plan = LogEntryDays.plan(
          from,
          to,
          skipNonWorkingDays,
          planning.workDays,
          planning.taskStart,
          planning.taskEnd.getOrElse(LocalDate.MAX),
          taken
        )
        created <- plan.toCreate.traverse { day =>
          val entry = LogEntry(UUID.randomUUID(), taskId, createdBy, now, day)
          val version = LogEntryVersion(UUID.randomUUID(), entry.id, text, status, createdBy, now, now)
          for {
            savedEntry <- logEntryRepo.insert(entry)
            savedVersion <- logEntryVersionRepo.insert(version.copy(logEntryId = savedEntry.id))
          } yield LogEntryWithOneVersion(savedEntry, savedVersion)
        }
      } yield (BulkLogEntriesResult(created, plan.skipped): BulkLogEntriesResult).asRight[TgError])
        .transact(transactor)
        .recoverWith { case UnexpectedEnd => IO.pure(Left(TaskNotFound)) }
    }

  /** Saves a new version and moves the entry to `logDate` in one transaction. A date change is rejected when the task
    * already has another log entry for that day.
    */
  def updateLogEntry(
    logEntryId: UUID,
    logDate: LocalDate,
    newVersion: LogEntryVersion
  ): IO[Either[LogEntryError, LogEntryWithOneVersion]] =
    (for {
      entry <- logEntryRepo.findById(logEntryId)
      taken <-
        if (entry.logDate == logDate) false.pure[ConnectionIO]
        else logEntryRepo.existsByTaskIdAndLogDateExcluding(entry.taskId, logDate, logEntryId)
      result <-
        if (taken) (LogEntryAlreadyExistsForDay: LogEntryError).asLeft[LogEntryWithOneVersion].pure[ConnectionIO]
        else
          for {
            _ <- if (entry.logDate == logDate) 0.pure[ConnectionIO] else logEntryRepo.updateLogDate(logEntryId, logDate)
            savedVersion <- logEntryVersionRepo.insert(newVersion.copy(logEntryId = logEntryId))
          } yield LogEntryWithOneVersion(entry.copy(logDate = logDate), savedVersion).asRight[LogEntryError]
    } yield result)
      .transact(transactor)
      .recoverWith { case UnexpectedEnd =>
        IO.pure(Left(LogEntryNotFound))
      }

  def saveNewVersion(
    logEntryId: UUID,
    newVersion: LogEntryVersion
  ): IO[Either[LogEntryError, LogEntryWithOneVersion]] =
    (for {
      entry <- logEntryRepo.findById(logEntryId)
      savedVersion <- logEntryVersionRepo.insert(newVersion.copy(logEntryId = logEntryId))
    } yield LogEntryWithOneVersion(entry, savedVersion))
      .transact(transactor)
      .map(Right(_))
      .recoverWith { case UnexpectedEnd =>
        IO.pure(Left(LogEntryNotFound))
      }

  def findPaginatedByTaskId(taskId: UUID, page: DbPageRequest): IO[PaginatedResponse[LogEntryWithVersions]] =
    (for {
      entriesPage <- logEntryRepo.findPaginatedByTaskId(taskId, page)
      combined <- entriesPage.items.traverse(logEntry =>
        logEntryVersionRepo
          .findLatestByLogEntryId(logEntry.id)
          .map(logEntryVersion => LogEntryWithVersions(logEntry, Seq(logEntryVersion)))
      )
    } yield entriesPage.copy(items = combined)).transact(transactor)

  def findPaginatedByProjectId(
    projectId: UUID,
    filter: LogEntryFilter,
    page: DbPageRequest
  ): IO[PaginatedResponse[LogEntryWithVersions]] =
    (for {
      entriesPage <- logEntryRepo.findPaginatedByProjectId(projectId, filter, page)
      combined <- entriesPage.items.traverse(logEntry =>
        logEntryVersionRepo
          .findLatestByLogEntryId(logEntry.id)
          .map(logEntryVersion => LogEntryWithVersions(logEntry, Seq(logEntryVersion)))
      )
    } yield entriesPage.copy(items = combined)).transact(transactor)

  def listVersions(logEntryId: UUID, page: DbPageRequest): IO[PaginatedResponse[LogEntryVersion]] =
    logEntryVersionRepo.findPaginatedByLogEntryId(logEntryId, page).transact(transactor)

  def updateVersionContent(
    version: UUID,
    text: String,
    status: LogEntryStatus
  ): IO[Either[LogEntryError, LogEntryVersion]] =
    (for {
      existingVersion <- logEntryVersionRepo.findByVersion(version)
      latestVersion <- logEntryVersionRepo.findLatestByLogEntryId(existingVersion.logEntryId)
      result <-
        if (existingVersion.version == latestVersion.version)
          (CannotEditLatestVersion: LogEntryError).asLeft[LogEntryVersion].pure[doobie.ConnectionIO]
        else
          logEntryVersionRepo
            .updateContent(existingVersion.withNewContent(text, status))
            .map(_.asRight[LogEntryError])
    } yield result)
      .transact(transactor)
      .recoverWith { case UnexpectedEnd =>
        IO.pure(Left(VersionNotFound))
      }

  def deleteVersion(version: UUID): IO[Either[LogEntryError, Int]] =
    (for {
      existingVersion <- logEntryVersionRepo.findByVersion(version)
      latestVersion <- logEntryVersionRepo.findLatestByLogEntryId(existingVersion.logEntryId)
      result <-
        if (existingVersion.version != latestVersion.version)
          logEntryVersionRepo.deleteByVersion(version).map(_.asRight[LogEntryError])
        else
          logEntryVersionRepo
            .countByLogEntryId(existingVersion.logEntryId)
            .flatMap(count =>
              if (count <= 1)
                (CannotDeleteLastVersion: LogEntryError).asLeft[Int].pure[doobie.ConnectionIO]
              else
                logEntryVersionRepo.deleteByVersion(version).map(_.asRight[LogEntryError])
            )
    } yield result)
      .transact(transactor)
      .recoverWith { case UnexpectedEnd =>
        IO.pure(Left(VersionNotFound))
      }

  /** The tombstone is written in the same transaction, for the export. */
  def deleteLogEntry(id: UUID): IO[Either[LogEntryError, Int]] =
    logEntryRepo
      .findOptionById(id)
      .flatMap {
        case None => (LogEntryNotFound: LogEntryError).asLeft[Int].pure[ConnectionIO]
        case Some(logEntry) =>
          for {
            task <- taskRepo.findById(logEntry.taskId)
            deleted <- logEntryRepo.deleteById(id)
            tombstone = DeletedEntity(task.projectId, DeletedEntityType.LogEntry, id, tgClock.currentInstant)
            _ <- if (deleted > 0) deletedEntityRepo.insertAll(List(tombstone)) else 0.pure[ConnectionIO]
          } yield Either.cond(deleted > 0, deleted, LogEntryNotFound: LogEntryError)
      }
      .transact(transactor)

}
