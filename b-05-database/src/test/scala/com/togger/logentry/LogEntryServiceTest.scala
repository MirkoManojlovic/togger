package com.togger.logentry

import cats.effect.unsafe.implicits.global
import cats.implicits._
import com.togger.TestLoggingJvm
import com.togger.common.DbPageRequest
import com.togger.common.PaginatedResponse
import com.togger.common.TgClockImpl
import com.togger.common.TgIds
import com.togger.common.TimeHelpers
import com.togger.db.MockedTransactor
import com.togger.deletedentity.DeletedEntity
import com.togger.deletedentity.DeletedEntityRepo
import com.togger.deletedentity.DeletedEntityType
import com.togger.logentry.LogEntryError.CannotDeleteLastVersion
import com.togger.logentry.LogEntryError.CannotEditLatestVersion
import com.togger.logentry.LogEntryError.DateRangeTooLong
import com.togger.logentry.LogEntryError.InvalidDateRange
import com.togger.logentry.LogEntryError.LogEntryAlreadyExistsForDay
import com.togger.logentry.LogEntryError.LogEntryNotFound
import com.togger.suites.TestNameHelper
import com.togger.dto.SkipReason
import com.togger.dto.SkippedLogDay
import com.togger.task.Task
import com.togger.task.TaskError.TaskNotFound
import com.togger.task.TaskRepo
import doobie.ConnectionIO
import doobie.implicits._
import org.scalamock.scalatest.AsyncMockFactory
import org.scalatest.Checkpoints
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AsyncWordSpec

import java.time.LocalDate
import java.util.UUID

class LogEntryServiceTest
    extends AsyncWordSpec
    with AsyncMockFactory
    with Matchers
    with TestNameHelper
    with MockedTransactor
    with TimeHelpers
    with Checkpoints
    with TestLoggingJvm {

  val logEntryRepo: LogEntryRepo = mock[LogEntryRepo]
  val logEntryVersionRepo: LogEntryVersionRepo = mock[LogEntryVersionRepo]

  val taskRepo: TaskRepo = mock[TaskRepo]
  val deletedEntityRepo: DeletedEntityRepo = mock[DeletedEntityRepo]

  val service = new LogEntryService(
    logEntryRepo,
    logEntryVersionRepo,
    taskRepo,
    deletedEntityRepo,
    new TgClockImpl,
    transactorMock
  )

  val taskId: UUID = UUID.randomUUID()
  val accountId: UUID = TgIds.UNASSIGNED_UUID

  def newLogEntry() = LogEntry(
    id = UUID.randomUUID(),
    taskId = taskId,
    createdBy = accountId,
    createdAt = nowAsInstant,
    logDate = nowAsLocalDate
  )

  def newVersion(suffix: String) = LogEntryVersion(
    version = UUID.randomUUID(),
    logEntryId = UUID.randomUUID(),
    text = s"external $suffix",
    status = LogEntryStatus.InProgress,
    createdBy = accountId,
    createdAt = nowAsInstant,
    updatedAt = nowAsInstant
  )

  private val monday = LocalDate.of(2026, 10, 5)
  private val projectId = UUID.randomUUID()

  private def planning(taskEnd: Option[LocalDate]) =
    (_: UUID, _: UUID) =>
      BulkPlanning(com.togger.common.WorkDayCalendar.DefaultWorkDays, monday.minusDays(30), taskEnd).pure[ConnectionIO]

  private def bulk(
    from: LocalDate,
    to: LocalDate,
    skipNonWorkingDays: Boolean = true,
    taskEnd: Option[LocalDate] = None
  ) =
    service.createLogEntriesBulk(
      taskId,
      from,
      to,
      skipNonWorkingDays,
      "same text",
      LogEntryStatus.InProgress,
      accountId,
      nowAsInstant,
      planning(taskEnd)
    )

  private def expectTask(): Unit =
    (taskRepo.findById _)
      .expects(taskId)
      .returns(Task(taskId, projectId, accountId, nowAsInstant).pure[ConnectionIO])

  private def expectInsertsEchoing(): Unit = {
    (logEntryRepo.insert _).expects(*).onCall((e: LogEntry) => e.pure[ConnectionIO]).anyNumberOfTimes()
    (logEntryVersionRepo.insert _).expects(*).onCall((v: LogEntryVersion) => v.pure[ConnectionIO]).anyNumberOfTimes()
  }

  testNameFromClassName should {

    "create a log entry with a single version" in {
      val logEntry = newLogEntry()
      val version = newVersion("v1").copy(logEntryId = logEntry.id)

      (logEntryRepo.insert _).expects(logEntry).returns(logEntry.pure[ConnectionIO])
      (logEntryVersionRepo.insert _).expects(version).returns(version.pure[ConnectionIO])
      (logEntryVersionRepo.findPaginatedByLogEntryId _)
        .expects(logEntry.id, DbPageRequest.default)
        .returns(PaginatedResponse.of(1, 20, List(version), 1L).pure[ConnectionIO])

      (for {
        result <- service.createLogEntry(logEntry, version)
        savedEntry = result.logEntry
        savedVersion = result.version
        versions <- service.listVersions(savedEntry.id, DbPageRequest.default).map(_.items)
      } yield {
        val cp = new Checkpoint
        cp(versions shouldBe List(savedVersion))
        cp.reportAll()
        savedVersion.logEntryId shouldBe savedEntry.id
      }).unsafeToFuture()
    }

    "create a log entry when the task has none for that day" in {
      val logEntry = newLogEntry()
      val version = newVersion("v1").copy(logEntryId = logEntry.id)

      (logEntryRepo.existsByTaskIdAndLogDate _)
        .expects(taskId, logEntry.logDate)
        .returns(false.pure[ConnectionIO])
      (logEntryRepo.insert _).expects(logEntry).returns(logEntry.pure[ConnectionIO])
      (logEntryVersionRepo.insert _).expects(version).returns(version.pure[ConnectionIO])

      service
        .createLogEntryOncePerDay(logEntry, version)
        .map(_ shouldBe Right(LogEntryWithOneVersion(logEntry, version)))
        .unsafeToFuture()
    }

    "reject a second log entry for the same task on the same day" in {
      val logEntry = newLogEntry()
      val version = newVersion("v1").copy(logEntryId = logEntry.id)

      (logEntryRepo.existsByTaskIdAndLogDate _)
        .expects(taskId, logEntry.logDate)
        .returns(true.pure[ConnectionIO])

      service
        .createLogEntryOncePerDay(logEntry, version)
        .map(_ shouldBe Left(LogEntryAlreadyExistsForDay))
        .unsafeToFuture()
    }

    "move a log entry to a free day together with its new version" in {
      val logEntry = newLogEntry()
      val newDate = logEntry.logDate.plusDays(3)
      val version = newVersion("v2").copy(logEntryId = logEntry.id)

      (logEntryRepo.findById _).expects(logEntry.id).returns(logEntry.pure[ConnectionIO])
      (logEntryRepo.existsByTaskIdAndLogDateExcluding _)
        .expects(taskId, newDate, logEntry.id)
        .returns(false.pure[ConnectionIO])
      (logEntryRepo.updateLogDate _).expects(logEntry.id, newDate).returns(1.pure[ConnectionIO])
      (logEntryVersionRepo.insert _).expects(version).returns(version.pure[ConnectionIO])

      service
        .updateLogEntry(logEntry.id, newDate, version)
        .map(_ shouldBe Right(LogEntryWithOneVersion(logEntry.copy(logDate = newDate), version)))
        .unsafeToFuture()
    }

    "reject moving a log entry to a day the task already has another entry for" in {
      val logEntry = newLogEntry()
      val newDate = logEntry.logDate.plusDays(3)
      val version = newVersion("v2").copy(logEntryId = logEntry.id)

      (logEntryRepo.findById _).expects(logEntry.id).returns(logEntry.pure[ConnectionIO])
      (logEntryRepo.existsByTaskIdAndLogDateExcluding _)
        .expects(taskId, newDate, logEntry.id)
        .returns(true.pure[ConnectionIO])

      service
        .updateLogEntry(logEntry.id, newDate, version)
        .map(_ shouldBe Left(LogEntryAlreadyExistsForDay))
        .unsafeToFuture()
    }

    "only save the version when the log date does not change" in {
      val logEntry = newLogEntry()
      val version = newVersion("v2").copy(logEntryId = logEntry.id)

      (logEntryRepo.findById _).expects(logEntry.id).returns(logEntry.pure[ConnectionIO])
      (logEntryVersionRepo.insert _).expects(version).returns(version.pure[ConnectionIO])

      service
        .updateLogEntry(logEntry.id, logEntry.logDate, version)
        .map(_ shouldBe Right(LogEntryWithOneVersion(logEntry, version)))
        .unsafeToFuture()
    }

    "save a new version on every save, keeping old ones and moving the latest" in {
      val logEntry = newLogEntry()
      val firstVersion = newVersion("v1").copy(logEntryId = logEntry.id)
      val secondVersion = newVersion("v2").copy(logEntryId = logEntry.id)

      (logEntryRepo.insert _).expects(logEntry).returns(logEntry.pure[ConnectionIO])
      (logEntryVersionRepo.insert _).expects(firstVersion).returns(firstVersion.pure[ConnectionIO])
      (logEntryRepo.findById _).expects(logEntry.id).returns(logEntry.pure[ConnectionIO])
      (logEntryVersionRepo.insert _).expects(secondVersion).returns(secondVersion.pure[ConnectionIO])
      (logEntryRepo.findPaginatedByTaskId _)
        .expects(taskId, DbPageRequest.default)
        .returns(PaginatedResponse.of(1, 20, List(logEntry), 1L).pure[ConnectionIO])
      (logEntryVersionRepo.findLatestByLogEntryId _).expects(logEntry.id).returns(secondVersion.pure[ConnectionIO])
      (logEntryVersionRepo.findPaginatedByLogEntryId _)
        .expects(logEntry.id, DbPageRequest.default)
        .returns(PaginatedResponse.of(1, 20, List(secondVersion, firstVersion), 2L).pure[ConnectionIO])

      (for {
        created <- service.createLogEntry(logEntry, firstVersion)
        savedEntry = created.logEntry
        secondResult <- service.saveNewVersion(savedEntry.id, secondVersion)
        savedSecondVersion = secondResult.toOption.get.version
        current <- service.findPaginatedByTaskId(taskId, DbPageRequest.default).map(_.items)
        allVersions <- service.listVersions(savedEntry.id, DbPageRequest.default).map(_.items)
      } yield {
        val cp = new Checkpoint
        cp(allVersions.map(_.version) shouldBe List(savedSecondVersion.version, firstVersion.version))
        cp(current.map(_.versions.head.version) shouldBe List(savedSecondVersion.version))
        cp.reportAll()
        current.map(_.logEntry.id) shouldBe List(savedEntry.id)
      }).unsafeToFuture()
    }

    "reject updating the latest version in place, but allow updating an older one" in {
      val logEntry = newLogEntry()
      val firstVersion = newVersion("v1").copy(logEntryId = logEntry.id)
      val secondVersion = newVersion("v2").copy(logEntryId = logEntry.id)
      val editedFirstVersion =
        firstVersion.withNewContent("old external edit", LogEntryStatus.Completed)

      (logEntryRepo.insert _).expects(logEntry).returns(logEntry.pure[ConnectionIO])
      (logEntryVersionRepo.insert _).expects(firstVersion).returns(firstVersion.pure[ConnectionIO])
      (logEntryRepo.findById _).expects(logEntry.id).returns(logEntry.pure[ConnectionIO])
      (logEntryVersionRepo.insert _).expects(secondVersion).returns(secondVersion.pure[ConnectionIO])
      (logEntryVersionRepo.findByVersion _).expects(secondVersion.version).returns(secondVersion.pure[ConnectionIO])
      (logEntryVersionRepo.findLatestByLogEntryId _).expects(logEntry.id).returns(secondVersion.pure[ConnectionIO])
      (logEntryVersionRepo.findByVersion _).expects(firstVersion.version).returns(firstVersion.pure[ConnectionIO])
      (logEntryVersionRepo.findLatestByLogEntryId _).expects(logEntry.id).returns(secondVersion.pure[ConnectionIO])
      (logEntryVersionRepo.updateContent _).expects(editedFirstVersion).returns(editedFirstVersion.pure[ConnectionIO])

      (for {
        created <- service.createLogEntry(logEntry, firstVersion)
        savedEntry = created.logEntry
        secondResult <- service.saveNewVersion(savedEntry.id, secondVersion)
        savedSecondVersion = secondResult.toOption.get.version
        editLatestResult <- service.updateVersionContent(
          savedSecondVersion.version,
          "edited external",
          LogEntryStatus.Completed
        )
        editOldResult <- service.updateVersionContent(
          firstVersion.version,
          "old external edit",
          LogEntryStatus.Completed
        )
      } yield {
        val cp = new Checkpoint
        cp(editLatestResult shouldBe Left(CannotEditLatestVersion))
        cp.reportAll()
        editOldResult.map(_.text) shouldBe Right("old external edit")
      }).unsafeToFuture()
    }

    "auto-promote the previous version when the latest is deleted, and reject deleting the last one" in {
      val logEntry = newLogEntry()
      val firstVersion = newVersion("v1").copy(logEntryId = logEntry.id)
      val secondVersion = newVersion("v2").copy(logEntryId = logEntry.id)

      (logEntryRepo.insert _).expects(logEntry).returns(logEntry.pure[ConnectionIO])
      (logEntryVersionRepo.insert _).expects(firstVersion).returns(firstVersion.pure[ConnectionIO])
      (logEntryRepo.findById _).expects(logEntry.id).returns(logEntry.pure[ConnectionIO])
      (logEntryVersionRepo.insert _).expects(secondVersion).returns(secondVersion.pure[ConnectionIO])

      (logEntryVersionRepo.findByVersion _).expects(secondVersion.version).returns(secondVersion.pure[ConnectionIO])
      (logEntryVersionRepo.findLatestByLogEntryId _).expects(logEntry.id).returns(secondVersion.pure[ConnectionIO])
      (logEntryVersionRepo.countByLogEntryId _).expects(logEntry.id).returns(2.pure[ConnectionIO])
      (logEntryVersionRepo.deleteByVersion _).expects(secondVersion.version).returns(1.pure[ConnectionIO])

      (logEntryVersionRepo.findLatestByLogEntryId _).expects(logEntry.id).returns(firstVersion.pure[ConnectionIO])

      (logEntryVersionRepo.findByVersion _).expects(firstVersion.version).returns(firstVersion.pure[ConnectionIO])
      (logEntryVersionRepo.findLatestByLogEntryId _).expects(logEntry.id).returns(firstVersion.pure[ConnectionIO])
      (logEntryVersionRepo.countByLogEntryId _).expects(logEntry.id).returns(1.pure[ConnectionIO])

      (for {
        created <- service.createLogEntry(logEntry, firstVersion)
        savedEntry = created.logEntry
        secondResult <- service.saveNewVersion(savedEntry.id, secondVersion)
        savedSecondVersion = secondResult.toOption.get.version
        deleteLatestResult <- service.deleteVersion(savedSecondVersion.version)
        latestAfterDelete <- logEntryVersionRepo.findLatestByLogEntryId(savedEntry.id).transact(transactorMock)
        deleteLastResult <- service.deleteVersion(firstVersion.version)
      } yield {
        val cp = new Checkpoint
        cp(deleteLatestResult shouldBe Right(1))
        cp(latestAfterDelete shouldBe firstVersion)
        cp.reportAll()
        deleteLastResult shouldBe Left(CannotDeleteLastVersion)
      }).unsafeToFuture()
    }

    "create one entry per free work day of a range and report the skipped days" in {
      val takenDay = monday.plusDays(1)
      expectTask()
      (logEntryRepo.findLogDatesByTaskIdBetween _)
        .expects(taskId, monday, monday.plusDays(7))
        .returns(Set(takenDay).pure[ConnectionIO])
      expectInsertsEchoing()

      bulk(monday, monday.plusDays(7))
        .map { result =>
          val done = result.toOption.get
          val cp = new Checkpoint
          cp(done.created.map(_.logEntry.logDate) shouldBe List(0, 2, 3, 4, 7).map(monday.plusDays(_)))
          cp(done.created.map(_.version.text).distinct shouldBe List("same text"))
          cp(done.created.map(_.logEntry.id).distinct.size shouldBe 5)
          cp(
            done.skipped shouldBe List(
              SkippedLogDay(takenDay, SkipReason.AlreadyHasEntry),
              SkippedLogDay(monday.plusDays(5), SkipReason.NonWorkingDay),
              SkippedLogDay(monday.plusDays(6), SkipReason.NonWorkingDay)
            )
          )
          cp.reportAll()
          succeed
        }
        .unsafeToFuture()
    }

    "create nothing when every day is taken" in {
      expectTask()
      (logEntryRepo.findLogDatesByTaskIdBetween _)
        .expects(taskId, monday, monday.plusDays(1))
        .returns(Set(monday, monday.plusDays(1)).pure[ConnectionIO])

      bulk(monday, monday.plusDays(1))
        .map { result =>
          val done = result.toOption.get
          done.created shouldBe Nil
          done.skipped.map(_.reason).distinct shouldBe List(SkipReason.AlreadyHasEntry)
        }
        .unsafeToFuture()
    }

    "skip days after the end of the task" in {
      expectTask()
      (logEntryRepo.findLogDatesByTaskIdBetween _)
        .expects(taskId, monday, monday.plusDays(2))
        .returns(Set.empty[LocalDate].pure[ConnectionIO])
      expectInsertsEchoing()

      bulk(monday, monday.plusDays(2), taskEnd = Some(monday.plusDays(1)))
        .map { result =>
          val done = result.toOption.get
          done.created.map(_.logEntry.logDate) shouldBe List(monday, monday.plusDays(1))
          done.skipped shouldBe List(SkippedLogDay(monday.plusDays(2), SkipReason.OutsideTaskRange))
        }
        .unsafeToFuture()
    }

    "reject a reversed range and a range that is too long without touching the database" in {
      (for {
        reversed <- bulk(monday, monday.minusDays(1))
        tooLong <- bulk(monday, monday.plusDays(LogEntryDays.MaxRangeDays.toLong))
      } yield {
        val cp = new Checkpoint
        cp(reversed shouldBe Left(InvalidDateRange))
        cp.reportAll()
        tooLong shouldBe Left(DateRangeTooLong(LogEntryDays.MaxRangeDays))
      }).unsafeToFuture()
    }

    "report an unknown task as not found" in {
      (taskRepo.findById _)
        .expects(taskId)
        .returns(
          doobie.free.connection.raiseError[Task](doobie.util.invariant.UnexpectedEnd)
        )

      bulk(monday, monday).map(_ shouldBe Left(TaskNotFound)).unsafeToFuture()
    }

    "delete a log entry with a tombstone in the project, and report an unknown one as not found" in {
      val logEntry = newLogEntry()
      val unknownId = UUID.randomUUID()
      val task = Task(taskId, UUID.randomUUID(), accountId, nowAsInstant)

      (logEntryRepo.findOptionById _).expects(logEntry.id).returns(Option(logEntry).pure[ConnectionIO])
      (taskRepo.findById _).expects(taskId).returns(task.pure[ConnectionIO])
      (logEntryRepo.deleteById _).expects(logEntry.id).returns(1.pure[ConnectionIO])
      (deletedEntityRepo.insertAll _)
        .expects(where { (tombstones: List[DeletedEntity]) =>
          tombstones.map(t => (t.projectId, t.entityType, t.entityId)) ==
            List((task.projectId, DeletedEntityType.LogEntry, logEntry.id))
        })
        .returns(1.pure[ConnectionIO])
      (logEntryRepo.findOptionById _).expects(unknownId).returns(Option.empty[LogEntry].pure[ConnectionIO])

      (for {
        deleted <- service.deleteLogEntry(logEntry.id)
        missing <- service.deleteLogEntry(unknownId)
      } yield {
        val cp = new Checkpoint
        cp(deleted shouldBe Right(1))
        cp.reportAll()
        missing shouldBe Left(LogEntryNotFound)
      }).unsafeToFuture()
    }

  }

}
