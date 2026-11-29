package com.togger.controllers.logentry

import cats.effect.IO
import com.togger.account.AccountNameLookup
import com.togger.common.TgClock
import com.togger.common.TgError._
import com.togger.common.TgJsonSuccess
import com.togger.controllers.common.PageRequestValidation
import com.togger.controllers.logentry.LogEntryDtoMapper.toDto
import com.togger.controllers.logentry.LogEntryDtoMapper.toVersionDto
import com.togger.dto.CreateLogEntriesBulkResp
import com.togger.dto.LogEntryDto
import com.togger.dto.LogEntryVersionDto
import com.togger.logentry.BulkPlanning
import com.togger.logentry.LogEntry
import com.togger.logentry.LogEntryEndpoints
import com.togger.logentry.LogEntryService
import com.togger.logentry.LogEntryVersion
import com.togger.project.ProjectRepo
import com.togger.task.TaskVersionRepo

import java.util.UUID

class LogEntryController(
  logEntryEndpoints: LogEntryEndpoints,
  logEntryService: LogEntryService,
  accountNameLookup: AccountNameLookup,
  tgClock: TgClock,
  projectRepo: ProjectRepo,
  taskVersionRepo: TaskVersionRepo
) {

  // The client sends only the day (logDate); when the entry and its versions were written is the server's time.
  val save = logEntryEndpoints.saveEndpoint.serverLogic { _ => dto =>
    val now = tgClock.currentInstant
    val logEntry = LogEntry(
      id = UUID.randomUUID(),
      taskId = dto.taskId,
      createdBy = dto.createdBy,
      createdAt = now,
      logDate = dto.logDate
    )
    val firstVersion = LogEntryVersion(
      version = UUID.randomUUID(),
      logEntryId = logEntry.id,
      text = dto.text,
      status = dto.status,
      createdBy = dto.createdBy,
      createdAt = now,
      updatedAt = now
    )

    logEntryService
      .createLogEntryOncePerDay(logEntry, firstVersion)
      .flatMap {
        case Right(result) =>
          accountNameLookup
            .namesByIds(Set(result.logEntry.createdBy))
            .map(names => TgJsonSuccess.justBodyRight(toDto(result.logEntry, result.version, names)))
        case Left(error) => IO.pure(error.toBadRequestLeft[LogEntryDto])
      }
  }

  val saveBulk = logEntryEndpoints.saveBulkEndpoint.serverLogic { auth => req =>
    logEntryService
      .createLogEntriesBulk(
        taskId = req.taskId,
        from = req.from,
        to = req.to,
        skipNonWorkingDays = req.skipNonWorkingDays,
        text = req.text,
        status = req.status,
        createdBy = auth.body.get.id,
        now = tgClock.currentInstant,
        planningOf = (taskId, projectId) =>
          for {
            project <- projectRepo.findById(projectId)
            latest <- taskVersionRepo.findLatestByTaskId(taskId)
          } yield BulkPlanning(project.workDays, latest.startDate, latest.endDate)
      )
      .flatMap {
        case Right(result) =>
          accountNameLookup
            .namesByIds(result.created.map(_.logEntry.createdBy).toSet)
            .map { names =>
              val created = result.created.map(r => toDto(r.logEntry, r.version, names))
              TgJsonSuccess.justBodyRight(CreateLogEntriesBulkResp(created, result.skipped))
            }
        case Left(error) => IO.pure(error.toBadRequestLeft[CreateLogEntriesBulkResp])
      }
  }

  val findByTaskId = logEntryEndpoints.findByTaskId.serverLogic { _ => request =>
    val (taskId, pageRequest) = request
    PageRequestValidation.withPage(pageRequest) { page =>
      logEntryService
        .findPaginatedByTaskId(taskId, page)
        .flatMap(entriesPage =>
          accountNameLookup
            .namesByIds(entriesPage.items.map(_.logEntry.createdBy).toSet)
            .map(names =>
              TgJsonSuccess
                .justBodyRight(entriesPage.mapItem(entry => toDto(entry.logEntry, entry.versions.head, names)))
            )
        )
    }
  }

  val findByProjectId = logEntryEndpoints.findByProjectIdEndpoint.serverLogic { _ => request =>
    val (projectId, filter, pageRequest) = request
    PageRequestValidation.withPage(pageRequest) { page =>
      logEntryService
        .findPaginatedByProjectId(projectId, filter, page)
        .flatMap(entriesPage =>
          accountNameLookup
            .namesByIds(entriesPage.items.map(_.logEntry.createdBy).toSet)
            .map(names =>
              TgJsonSuccess
                .justBodyRight(entriesPage.mapItem(entry => toDto(entry.logEntry, entry.latestVersion, names)))
            )
        )
    }
  }

  val updateLogEntry = logEntryEndpoints.updateEndpoint.serverLogic { _ => dto =>
    val now = tgClock.currentInstant
    val newVersion = LogEntryVersion(
      version = UUID.randomUUID(),
      logEntryId = dto.id,
      text = dto.text,
      status = dto.status,
      createdBy = dto.createdBy,
      createdAt = now,
      updatedAt = now
    )

    logEntryService
      .updateLogEntry(dto.id, dto.logDate, newVersion)
      .flatMap {
        case Right(result) =>
          accountNameLookup
            .namesByIds(Set(result.logEntry.createdBy))
            .map(names => TgJsonSuccess.justBodyRight(toDto(result.logEntry, result.version, names)))
        case Left(error) => IO.pure(error.toBadRequestLeft[LogEntryDto])
      }
  }

  val listVersions = logEntryEndpoints.listVersionsEndpoint.serverLogic { _ => request =>
    val (logEntryId, pageRequest) = request
    PageRequestValidation.withPage(pageRequest) { page =>
      logEntryService
        .listVersions(logEntryId, page)
        .map(versionsPage => TgJsonSuccess.justBodyRight(versionsPage.mapItem(toVersionDto)))
    }
  }

  val updateVersion = logEntryEndpoints.updateVersionEndpoint.serverLogic { _ => dto =>
    logEntryService
      .updateVersionContent(dto.version, dto.text, dto.status)
      .map {
        case Right(version) => TgJsonSuccess.justBodyRight(toVersionDto(version))
        case Left(error)    => error.toBadRequestLeft[LogEntryVersionDto]
      }
  }

  val delete = logEntryEndpoints.deleteEndpoint.serverLogic { _ => id =>
    logEntryService
      .deleteLogEntry(id)
      .map {
        case Right(_)    => TgJsonSuccess.justMessageRight("Log entry deleted successfully")
        case Left(error) => error.toBadRequestLeft[TgJsonSuccess.TgEmptyBody]
      }
  }

  val deleteVersion = logEntryEndpoints.deleteVersionEndpoint.serverLogic { _ => version =>
    logEntryService
      .deleteVersion(version)
      .map {
        case Right(_)    => TgJsonSuccess.justMessageRight("Log entry version deleted successfully")
        case Left(error) => error.toBadRequestLeft[TgJsonSuccess.TgEmptyBody]
      }
  }
}
