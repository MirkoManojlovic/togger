package com.togger.milestone

import cats.effect.IO
import com.togger.account.TgAccount
import com.togger.common.BusinessTgDbSpec
import com.togger.common.TgClockImpl
import com.togger.common.TimeHelpers
import com.togger.deletedentity.DeletedEntityRepoImpl
import com.togger.deletedentity.DeletedEntityType
import com.togger.organization.TgProject
import doobie.Transactor
import doobie.implicits._

import java.util.UUID

class MilestoneTombstoneTest extends BusinessTgDbSpec with TgAccount with TgProject with TimeHelpers {

  private val milestoneRepo = new MilestoneRepoImpl
  private val stepRepo = new MilestoneStepRepoImpl
  private val dateRepo = new MilestoneDateRepoImpl
  private val summaryRepo = new MilestoneSummaryRepoImpl
  private val deletedEntityRepo = new DeletedEntityRepoImpl
  private val clock = new TgClockImpl

  private def milestoneService(transactor: Transactor[IO]) =
    new MilestoneService(milestoneRepo, new MilestoneVersionRepoImpl, deletedEntityRepo, clock, transactor)

  private def stepService(transactor: Transactor[IO]) =
    new MilestoneStepService(
      stepRepo,
      new MilestoneStepVersionRepoImpl,
      milestoneRepo,
      deletedEntityRepo,
      clock,
      transactor
    )

  private def dateService(transactor: Transactor[IO]) =
    new MilestoneDateService(
      dateRepo,
      new MilestoneDateVersionRepoImpl,
      milestoneRepo,
      deletedEntityRepo,
      clock,
      transactor
    )

  private def summaryService(transactor: Transactor[IO]) =
    new MilestoneSummaryService(
      summaryRepo,
      new MilestoneSummaryVersionRepoImpl,
      milestoneRepo,
      deletedEntityRepo,
      clock,
      transactor
    )

  private def createMilestone(transactor: Transactor[IO]) =
    (for {
      orgAndProject <- createOrgAndProject
      projectId = orgAndProject._2.id
      milestone <- milestoneRepo.insert(Milestone(UUID.randomUUID(), projectId, nowAsInstant))
    } yield milestone).transact(transactor)

  private def tombstones(projectId: UUID, transactor: Transactor[IO]) =
    deletedEntityRepo
      .findAllByProjectId(projectId)
      .transact(transactor)
      .map(_.map(t => (t.entityType, t.entityId)).toSet)

  testNameFromClassName should {

    "record a tombstone for a deleted step" in { transactor =>
      for {
        milestone <- createMilestone(transactor)
        first <- MilestoneStepFixtures.insertStep(milestone.id, nowAsInstant, name = "First").transact(transactor)
        second <- MilestoneStepFixtures.insertStep(milestone.id, nowAsInstant, name = "Second").transact(transactor)
        deleted <- stepService(transactor).deleteMilestoneStep(second.id)
        found <- tombstones(milestone.projectId, transactor)
      } yield {
        first.id should not be second.id
        deleted shouldBe Right(1)
        found shouldBe Set((DeletedEntityType.MilestoneStep, second.id))
      }
    }

    "record no tombstone when the last step is refused" in { transactor =>
      for {
        milestone <- createMilestone(transactor)
        only <- MilestoneStepFixtures.insertStep(milestone.id, nowAsInstant, name = "Only").transact(transactor)
        deleted <- stepService(transactor).deleteMilestoneStep(only.id)
        found <- tombstones(milestone.projectId, transactor)
      } yield {
        deleted shouldBe Left(MilestoneStepError.LastStepOfMilestone)
        found shouldBe empty
      }
    }

    "record a tombstone for a deleted date and summary" in { transactor =>
      for {
        milestone <- createMilestone(transactor)
        date <- dateRepo.insert(MilestoneDate(UUID.randomUUID(), milestone.id, nowAsInstant)).transact(transactor)
        summary <- summaryRepo
          .insert(MilestoneSummary(UUID.randomUUID(), milestone.id, nowAsInstant))
          .transact(transactor)
        _ <- dateService(transactor).deleteMilestoneDate(date.id)
        _ <- summaryService(transactor).deleteMilestoneSummary(summary.id)
        found <- tombstones(milestone.projectId, transactor)
      } yield found shouldBe Set(
        (DeletedEntityType.MilestoneDate, date.id),
        (DeletedEntityType.MilestoneSummary, summary.id)
      )
    }

    "record no tombstone for a date that does not exist" in { transactor =>
      for {
        milestone <- createMilestone(transactor)
        deleted <- dateService(transactor).deleteMilestoneDate(UUID.randomUUID())
        found <- tombstones(milestone.projectId, transactor)
      } yield {
        deleted shouldBe 0
        found shouldBe empty
      }
    }

    "record tombstones for a deleted milestone and for its steps, dates and summaries" in { transactor =>
      for {
        milestone <- createMilestone(transactor)
        step <- MilestoneStepFixtures.insertStep(milestone.id, nowAsInstant).transact(transactor)
        date <- dateRepo.insert(MilestoneDate(UUID.randomUUID(), milestone.id, nowAsInstant)).transact(transactor)
        summary <- summaryRepo
          .insert(MilestoneSummary(UUID.randomUUID(), milestone.id, nowAsInstant))
          .transact(transactor)
        deleted <- milestoneService(transactor).deleteMilestone(milestone.id)
        found <- tombstones(milestone.projectId, transactor)
      } yield {
        deleted shouldBe 1
        found shouldBe Set(
          (DeletedEntityType.Milestone, milestone.id),
          (DeletedEntityType.MilestoneStep, step.id),
          (DeletedEntityType.MilestoneDate, date.id),
          (DeletedEntityType.MilestoneSummary, summary.id)
        )
      }
    }

    "record no tombstone when the milestone does not exist" in { transactor =>
      for {
        milestone <- createMilestone(transactor)
        deleted <- milestoneService(transactor).deleteMilestone(UUID.randomUUID())
        found <- tombstones(milestone.projectId, transactor)
      } yield {
        deleted shouldBe 0
        found shouldBe empty
      }
    }

  }

}
