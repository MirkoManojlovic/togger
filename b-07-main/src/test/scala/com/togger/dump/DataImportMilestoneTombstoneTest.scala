package com.togger.dump

import cats.effect.IO
import cats.implicits._
import com.togger.deletedentity.DeletedEntityType
import doobie.Transactor
import doobie.implicits._
import doobie.postgres.implicits._

import java.time.Instant
import java.util.UUID

class DataImportMilestoneTombstoneTest extends ExportImportTestSupport {

  private case class Fixture(accountId: UUID, projectId: UUID, milestoneId: UUID)

  private def createProject(transactor: Transactor[IO]): IO[Fixture] =
    (for {
      projectData <- createExportableProject(newExportPath())
      (account, project) = projectData
      milestoneId <- createMilestoneWithDate(project.id)
    } yield Fixture(account.id, project.id, milestoneId)).transact(transactor)

  private def clearTombstones(transactor: Transactor[IO], projectId: UUID): IO[Unit] =
    deletedEntityRepo
      .findAllByProjectId(projectId)
      .flatMap(_.traverse_(t => deletedEntityRepo.deleteByEntity(t.projectId, t.entityType, t.entityId)))
      .transact(transactor)

  private def statuses(result: Either[_, DataImportResult]): List[DataImportStatus] =
    result.toOption.get.results.filter(_.entityType == DataExportEntityType.Milestone).map(_.status)

  private def count(transactor: Transactor[IO], table: String, column: String, id: UUID): IO[Int] =
    (fr"select count(*) from" ++ doobie.Fragment.const(table) ++ fr"where" ++ doobie.Fragment.const(
      column
    ) ++ fr"= $id")
      .query[Int]
      .unique
      .transact(transactor)

  private def childId(transactor: Transactor[IO], table: String, milestoneId: UUID): IO[UUID] =
    (fr"select id from" ++ doobie.Fragment.const(table) ++ fr"where milestone_id = $milestoneId")
      .query[UUID]
      .to[List]
      .transact(transactor)
      .map(_.head)

  private def tombstoneKeys(transactor: Transactor[IO], projectId: UUID) =
    deletedEntityRepo
      .findAllByProjectId(projectId)
      .transact(transactor)
      .map(_.map(t => (t.entityType, t.entityId)).toSet)

  /** The tree before the deletion, and the tree after it (which carries the tombstones). */
  private def trees(transactor: Transactor[IO], fixture: Fixture)(deleteInProject: IO[Unit]) =
    for {
      older <- exportToFolder(transactor, fixture.projectId, fixture.accountId)
      olderCopy = newExportPath()
      _ = os.copy(older, olderCopy)
      _ <- deleteInProject
      newer <- exportToFolder(transactor, fixture.projectId, fixture.accountId)
    } yield (olderCopy, newer)

  testNameFromClassName should {

    "delete a milestone the tree deleted, with its steps, dates and summaries" in { transactor =>
      for {
        fixture <- createProject(transactor)
        built <- trees(transactor, fixture)(
          newMilestoneService(transactor).deleteMilestone(fixture.milestoneId).void
        )
        (older, newer) = built
        _ <- clearTombstones(transactor, fixture.projectId) // another database that still has the milestone
        restored <- newImportService(transactor).importProject(fixture.projectId, fixture.accountId, older.toString)
        imported <- newImportService(transactor).importProject(fixture.projectId, fixture.accountId, newer.toString)
        milestones <- count(transactor, "milestone", "id", fixture.milestoneId)
        steps <- count(transactor, "milestone_step", "milestone_id", fixture.milestoneId)
        tombstones <- tombstoneKeys(transactor, fixture.projectId)
      } yield {
        statuses(restored) shouldBe List(DataImportStatus.Inserted)
        statuses(imported) shouldBe List(DataImportStatus.Deleted)
        milestones shouldBe 0
        steps shouldBe 0
        tombstones.map(_._1) should contain allOf (DeletedEntityType.Milestone, DeletedEntityType.MilestoneStep,
        DeletedEntityType.MilestoneDate, DeletedEntityType.MilestoneSummary)
      }
    }

    "not bring back a milestone the project deleted from an older tree" in { transactor =>
      for {
        fixture <- createProject(transactor)
        older <- exportToFolder(transactor, fixture.projectId, fixture.accountId)
        _ <- newMilestoneService(transactor).deleteMilestone(fixture.milestoneId)
        imported <- newImportService(transactor).importProject(fixture.projectId, fixture.accountId, older.toString)
        milestones <- count(transactor, "milestone", "id", fixture.milestoneId)
      } yield {
        statuses(imported) shouldBe List(DataImportStatus.Skipped)
        milestones shouldBe 0
      }
    }

    "bring a milestone back that the tree changed after the project deleted it, and clear the tombstone" in {
      transactor =>
        for {
          fixture <- createProject(transactor)
          older <- exportToFolder(transactor, fixture.projectId, fixture.accountId)
          _ <- newMilestoneService(transactor).deleteMilestone(fixture.milestoneId)
          later = Instant.now().plusSeconds(3600)
          // the tree is changed by hand: its newest change is after the deletion
          _ = editIndex(older) { index =>
            val folder = DataExportEntityType.Milestone.folder
            val entries = index.entities(folder).map { case (id, entry) => id -> entry.copy(changedAt = Some(later)) }
            index.copy(entities = index.entities.updated(folder, entries))
          }
          imported <- newImportService(transactor).importProject(fixture.projectId, fixture.accountId, older.toString)
          milestones <- count(transactor, "milestone", "id", fixture.milestoneId)
          tombstones <- tombstoneKeys(transactor, fixture.projectId)
        } yield {
          statuses(imported) shouldBe List(DataImportStatus.Inserted)
          milestones shouldBe 1
          tombstones.map(_._2) should not contain fixture.milestoneId
        }
    }

    "delete a step the tree deleted, and not bring it back from an older tree" in { transactor =>
      for {
        fixture <- createProject(transactor)
        stepId <- createMilestoneStepAt(fixture.milestoneId, "Second", 1).transact(transactor)
        built <- trees(transactor, fixture)(
          newMilestoneStepService(transactor).deleteMilestoneStep(stepId).void
        )
        (older, newer) = built
        afterOlder <- newImportService(transactor).importProject(fixture.projectId, fixture.accountId, older.toString)
        stillGone <- count(transactor, "milestone_step", "id", stepId)
        _ <- clearTombstones(transactor, fixture.projectId) // another database that still has the step
        _ <- newImportService(transactor).importProject(fixture.projectId, fixture.accountId, older.toString)
        restored <- count(transactor, "milestone_step", "id", stepId)
        imported <- newImportService(transactor).importProject(fixture.projectId, fixture.accountId, newer.toString)
        deleted <- count(transactor, "milestone_step", "id", stepId)
        tombstones <- tombstoneKeys(transactor, fixture.projectId)
      } yield {
        afterOlder.isRight shouldBe true
        stillGone shouldBe 0
        restored shouldBe 1
        imported.isRight shouldBe true
        deleted shouldBe 0
        tombstones should contain((DeletedEntityType.MilestoneStep, stepId))
      }
    }

    "delete a date and a summary the tree deleted" in { transactor =>
      for {
        fixture <- createProject(transactor)
        dateId <- childId(transactor, "milestone_date", fixture.milestoneId)
        summaryId <- childId(transactor, "milestone_summary", fixture.milestoneId)
        built <- trees(transactor, fixture)(
          newMilestoneDateService(transactor).deleteMilestoneDate(dateId).void
        )
        (older, newer) = built
        _ <- clearTombstones(transactor, fixture.projectId)
        _ <- newImportService(transactor).importProject(fixture.projectId, fixture.accountId, older.toString)
        restored <- count(transactor, "milestone_date", "id", dateId)
        _ <- newImportService(transactor).importProject(fixture.projectId, fixture.accountId, newer.toString)
        deleted <- count(transactor, "milestone_date", "id", dateId)
        summaryKept <- count(transactor, "milestone_summary", "id", summaryId)
      } yield {
        restored shouldBe 1
        deleted shouldBe 0
        summaryKept shouldBe 1
      }
    }

    "write the tombstones of a deleted milestone and its children into the index" in { transactor =>
      for {
        fixture <- createProject(transactor)
        built <- trees(transactor, fixture)(
          newMilestoneService(transactor).deleteMilestone(fixture.milestoneId).void
        )
        newer = built._2
      } yield readIndex(newer).deleted.keySet shouldBe Set(
        DeletedEntityType.Milestone,
        DeletedEntityType.MilestoneStep,
        DeletedEntityType.MilestoneDate,
        DeletedEntityType.MilestoneSummary
      )
    }

    "report a milestone the database deleted as deleted, and one the disk deleted as pending delete" in { transactor =>
      for {
        fixture <- createProject(transactor)
        older <- exportToFolder(transactor, fixture.projectId, fixture.accountId) // the tree still has the milestone
        service = newExportService(transactor)
        statusOf = (r: Either[_, DataExportPathStatus]) =>
          r.toOption.get.entityStatuses.find(_.entityId == fixture.milestoneId).map(_.status)
        inSync <- service.checkImportStatus(fixture.projectId, fixture.accountId, older.toString)
        _ <- newMilestoneService(transactor).deleteMilestone(fixture.milestoneId)
        deleted <- service.checkImportStatus(fixture.projectId, fixture.accountId, older.toString)
      } yield {
        statusOf(inSync) shouldBe Some(DataExportSyncStatus.InSync)
        statusOf(deleted) shouldBe Some(DataExportSyncStatus.Deleted)
      }
    }

    "keep the last step of a milestone that the tree deleted" in { transactor =>
      for {
        fixture <- createProject(transactor)
        stepId <- childId(transactor, "milestone_step", fixture.milestoneId)
        root <- exportToFolder(transactor, fixture.projectId, fixture.accountId)
        deletedAt = Instant.now().plusSeconds(3600)
        _ = editIndex(root)(index =>
          index.copy(deleted =
            index.deleted.updated(DeletedEntityType.MilestoneStep, Map(stepId.toString -> deletedAt))
          )
        )
        imported <- newImportService(transactor).importProject(fixture.projectId, fixture.accountId, root.toString)
        kept <- count(transactor, "milestone_step", "id", stepId)
      } yield {
        statuses(imported) should contain(DataImportStatus.Skipped)
        kept shouldBe 1
      }
    }

  }

}
