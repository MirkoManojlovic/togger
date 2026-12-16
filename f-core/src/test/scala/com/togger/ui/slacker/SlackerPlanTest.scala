package com.togger.ui.slacker

import com.togger.common.suites.AsyncJsWordSpec
import com.togger.logentry.LogEntryStatus
import com.togger.task.TaskPriority
import com.togger.ui.teamdaily.TeamDailyEntryDraft
import com.togger.ui.teamdaily.TeamDailyTaskPlan

import java.time.LocalDate
import java.util.UUID

class SlackerPlanTest extends AsyncJsWordSpec {

  private val monday = LocalDate.of(2026, 10, 19)

  private def planOf(name: String, days: Seq[LocalDate], status: LogEntryStatus = LogEntryStatus.InProgress) =
    TeamDailyTaskPlan(
      UUID.randomUUID(),
      name,
      "▶️ In progress",
      days,
      status,
      TaskPriority.Medium,
      None,
      Seq.empty,
      monday,
      monday.plusDays(10)
    )

  private val days = Seq(monday, monday.plusDays(1), monday.plusDays(2))
  private val longer = planOf("A", days)
  private val shorter = planOf("B", Seq(monday))

  testNameFromClassName should {

    "choose every task when none was narrowed down" in { _ =>
      SlackerPlan.chosen(Seq(longer, shorter), None) shouldBe Seq(longer, shorter)
    }

    "keep only the chosen tasks" in { _ =>
      SlackerPlan.chosen(Seq(longer, shorter), Some(Set(shorter.taskId))) shouldBe Seq(shorter)
    }

    "walk the days of a task from today into the past by default" in { _ =>
      SlackerPlan.positions(Seq(longer), Set.empty) shouldBe
        SlackerPosition.ChooseTasks +: days.reverse.map(
          SlackerPosition.Fill(longer.taskId, _)
        ) :+ SlackerPosition.Review
    }

    "walk the days of a task from the past when it was asked for" in { _ =>
      SlackerPlan.positions(Seq(longer, shorter), Set(longer.taskId)) shouldBe
        SlackerPosition.ChooseTasks +: (days.map(SlackerPosition.Fill(longer.taskId, _)) :+
          SlackerPosition.Fill(shorter.taskId, monday)) :+ SlackerPosition.Review
    }

    "start the first day as the last status of the task" in { _ =>
      val withStatus = planOf("S", days, LogEntryStatus.Blocked)
      SlackerPlan.defaultEntry(withStatus, Set.empty, days.last, Map.empty) shouldBe
        TeamDailyEntryDraft(LogEntryStatus.Blocked, "")
    }

    "start a day as the day walked before it" in { _ =>
      val entries = Map(SlackerEntryKey(longer.taskId, days.last) -> TeamDailyEntryDraft(LogEntryStatus.Paused, "x"))
      SlackerPlan.defaultEntry(longer, Set.empty, days(1), entries).status shouldBe LogEntryStatus.Paused
    }

    "offer the days without a draft, except the current one, in the walking order" in { _ =>
      val entries = Map(SlackerEntryKey(longer.taskId, days(1)) -> TeamDailyEntryDraft(LogEntryStatus.Paused, "x"))
      SlackerPlan.selectableDays(longer, Set.empty, entries, days.last) shouldBe List(days.head)
      SlackerPlan.selectableDays(longer, Set.empty, Map.empty, days.last) shouldBe List(days(1), days.head)
      SlackerPlan.selectableDays(longer, Set(longer.taskId), Map.empty, days.head) shouldBe List(days(1), days.last)
    }

    "copy the draft of a day onto the picked days" in { _ =>
      val source = TeamDailyEntryDraft(LogEntryStatus.Blocked, "waiting for access")
      val from = SlackerEntryKey(longer.taskId, days.last)
      val copied = SlackerPlan.applyTo(Map(from -> source), longer, from, days.toSet)
      copied shouldBe Map(
        from -> source,
        SlackerEntryKey(longer.taskId, days.head) -> source,
        SlackerEntryKey(longer.taskId, days(1)) -> source
      )
    }

    "never overwrite a day that has a draft, nor copy to a day that is not missing" in { _ =>
      val source = TeamDailyEntryDraft(LogEntryStatus.Blocked, "new")
      val mine = TeamDailyEntryDraft(LogEntryStatus.Completed, "mine")
      val from = SlackerEntryKey(longer.taskId, days.last)
      val taken = SlackerEntryKey(longer.taskId, days.head)
      val entries = Map(from -> source, taken -> mine)
      val result = SlackerPlan.applyTo(entries, longer, from, Set(days.head, days(1), monday.plusDays(5)))
      result(taken) shouldBe mine
      result(SlackerEntryKey(longer.taskId, days(1))) shouldBe source
      result.contains(SlackerEntryKey(longer.taskId, monday.plusDays(5))) shouldBe false
    }

    "offer, copy to and save the upcoming days without walking them" in { _ =>
      val later = monday.plusDays(7)
      val task = longer.copy(upcomingDays = Seq(later))
      val source = TeamDailyEntryDraft(LogEntryStatus.Blocked, "waiting")
      val from = SlackerEntryKey(task.taskId, days.last)
      SlackerPlan.selectableDays(task, Set.empty, Map.empty, days.last) shouldBe List(days(1), days.head, later)
      val copied = SlackerPlan.applyTo(Map(from -> source), task, from, Set(later))
      copied(SlackerEntryKey(task.taskId, later)) shouldBe source
      SlackerPlan.daysToSave(task, copied) shouldBe days :+ later
      SlackerPlan.daysToSave(task, Map.empty) shouldBe days
      SlackerPlan.positions(Seq(task), Set.empty) shouldBe SlackerPlan.positions(Seq(longer), Set.empty)
    }

    "copy nothing when the day has no draft" in { _ =>
      val from = SlackerEntryKey(longer.taskId, days.last)
      SlackerPlan.applyTo(Map.empty, longer, from, days.toSet) shouldBe Map.empty
    }
  }
}
