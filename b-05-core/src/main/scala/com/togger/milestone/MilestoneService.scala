package com.togger.milestone

import cats.effect.IO
import cats.implicits._
import com.togger.common.DbPageRequest
import com.togger.common.PaginatedResponse
import com.togger.common.TgClock
import com.togger.deletedentity.DeletedEntity
import com.togger.deletedentity.DeletedEntityRepo
import com.togger.deletedentity.DeletedEntityType
import com.togger.dto.MilestoneFilter
import com.togger.logging.TgLogging
import com.togger.milestone.MilestoneError.CannotDeleteLastVersion
import com.togger.milestone.MilestoneError.CannotEditLatestVersion
import com.togger.milestone.MilestoneError.MilestoneError
import com.togger.milestone.MilestoneError.MilestoneNotFound
import com.togger.milestone.MilestoneError.VersionNotFound
import com.togger.util.SplunkMacro.sp
import doobie.ConnectionIO
import doobie.Transactor
import doobie.implicits._
import doobie.util.invariant.UnexpectedEnd

import java.time.LocalDate
import java.util.UUID

class MilestoneService(
  milestoneRepo: MilestoneRepo,
  milestoneVersionRepo: MilestoneVersionRepo,
  deletedEntityRepo: DeletedEntityRepo,
  tgClock: TgClock,
  transactor: Transactor[IO]
) extends TgLogging {

  def createMilestone(milestone: Milestone, firstVersion: MilestoneVersion): IO[MilestoneWithOneVersion] = {
    logger.info(s"Creating a ${sp(milestone)}, with ${sp(firstVersion)}")
    (for {
      savedMilestone <- milestoneRepo.insert(milestone)
      savedVersion <- milestoneVersionRepo.insert(firstVersion.copy(milestoneId = savedMilestone.id))
    } yield {
      logger.info(s"Milestone created successfully ${sp(savedMilestone)} with ${sp(savedVersion)}")
      MilestoneWithOneVersion(savedMilestone, savedVersion)
    }).transact(transactor)
  }

  def saveNewVersion(
    milestoneId: UUID,
    newVersion: MilestoneVersion
  ): IO[Either[MilestoneError, MilestoneWithOneVersion]] =
    (for {
      milestone <- milestoneRepo.findById(milestoneId)
      savedVersion <- milestoneVersionRepo.insert(newVersion.copy(milestoneId = milestoneId))
    } yield MilestoneWithOneVersion(milestone, savedVersion))
      .transact(transactor)
      .map(Right(_))
      .recoverWith { case UnexpectedEnd =>
        IO.pure(Left(MilestoneNotFound))
      }

  def findProjectId(milestoneId: UUID): IO[UUID] =
    milestoneRepo.findById(milestoneId).map(_.projectId).transact(transactor)

  def findProjectIdByVersion(version: UUID): IO[UUID] =
    (for {
      existingVersion <- milestoneVersionRepo.findByVersion(version)
      milestone <- milestoneRepo.findById(existingVersion.milestoneId)
    } yield milestone.projectId).transact(transactor)

  def getCurrent(milestoneId: UUID): IO[Either[MilestoneError, MilestoneWithOneVersion]] =
    (for {
      milestone <- milestoneRepo.findById(milestoneId)
      latestVersion <- milestoneVersionRepo.findLatestByMilestoneId(milestoneId)
    } yield MilestoneWithOneVersion(milestone, latestVersion))
      .transact(transactor)
      .map(Right(_))
      .recoverWith { case UnexpectedEnd =>
        IO.pure(Left(MilestoneNotFound))
      }

  def findPaginatedByProjectId(
    projectId: UUID,
    filter: MilestoneFilter,
    page: DbPageRequest
  ): IO[PaginatedResponse[MilestoneWithVersions]] =
    (for {
      milestonesPage <- milestoneRepo.findPaginatedByProjectId(projectId, filter, page)
      combined <- milestonesPage.items.traverse(milestone =>
        milestoneVersionRepo
          .findLatestByMilestoneId(milestone.id)
          .map(version => MilestoneWithVersions(milestone, Seq(version)))
      )
    } yield milestonesPage.copy(items = combined)).transact(transactor)

  def listVersions(milestoneId: UUID, page: DbPageRequest): IO[PaginatedResponse[MilestoneVersion]] =
    milestoneVersionRepo.findPaginatedByMilestoneId(milestoneId, page).transact(transactor)

  def updateVersionContent(
    version: UUID,
    name: String,
    description: String,
    status: MilestoneStatus = MilestoneStatus.InProgress,
    startDate: LocalDate,
    dueDate: LocalDate,
    endDate: Option[LocalDate] = None
  ): IO[Either[MilestoneError, MilestoneVersion]] =
    (for {
      existingVersion <- milestoneVersionRepo.findByVersion(version)
      latestVersion <- milestoneVersionRepo.findLatestByMilestoneId(existingVersion.milestoneId)
      result <-
        if (existingVersion.version == latestVersion.version)
          (CannotEditLatestVersion: MilestoneError).asLeft[MilestoneVersion].pure[doobie.ConnectionIO]
        else
          milestoneVersionRepo
            .updateContent(existingVersion.withNewContent(name, description, status, startDate, dueDate, endDate))
            .map(_.asRight[MilestoneError])
    } yield result)
      .transact(transactor)
      .recoverWith { case UnexpectedEnd =>
        IO.pure(Left(VersionNotFound))
      }

  def deleteVersion(version: UUID): IO[Either[MilestoneError, Int]] =
    (for {
      existingVersion <- milestoneVersionRepo.findByVersion(version)
      latestVersion <- milestoneVersionRepo.findLatestByMilestoneId(existingVersion.milestoneId)
      result <-
        if (existingVersion.version != latestVersion.version)
          milestoneVersionRepo.deleteByVersion(version).map(_.asRight[MilestoneError])
        else
          milestoneVersionRepo
            .countByMilestoneId(existingVersion.milestoneId)
            .flatMap(count =>
              if (count <= 1)
                (CannotDeleteLastVersion: MilestoneError).asLeft[Int].pure[doobie.ConnectionIO]
              else
                milestoneVersionRepo.deleteByVersion(version).map(_.asRight[MilestoneError])
            )
    } yield result)
      .transact(transactor)
      .recoverWith { case UnexpectedEnd =>
        IO.pure(Left(VersionNotFound))
      }

  /** The tombstones of the milestone and of its steps, dates and summaries are written in the same transaction, for the
    * export.
    */
  def deleteMilestone(id: UUID): IO[Int] =
    (for {
      milestone <- milestoneRepo.findById(id).attempt
      children <- milestone.fold(
        _ => MilestoneChildIds(Nil, Nil, Nil).pure[ConnectionIO],
        _ => milestoneRepo.findChildIds(id)
      )
      deleted <- milestoneRepo.deleteById(id)
      deletedAt = tgClock.currentInstant
      _ <- milestone match {
        case Right(found) if deleted > 0 =>
          def tombstones(entityType: String, ids: List[UUID]) =
            ids.map(DeletedEntity(found.projectId, entityType, _, deletedAt))
          deletedEntityRepo.insertAll(
            tombstones(DeletedEntityType.Milestone, List(id)) ++
              tombstones(DeletedEntityType.MilestoneStep, children.steps) ++
              tombstones(DeletedEntityType.MilestoneDate, children.dates) ++
              tombstones(DeletedEntityType.MilestoneSummary, children.summaries)
          )
        case _ => 0.pure[ConnectionIO]
      }
    } yield deleted).transact(transactor)

}
