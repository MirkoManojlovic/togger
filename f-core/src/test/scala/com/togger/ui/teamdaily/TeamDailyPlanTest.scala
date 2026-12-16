package com.togger.ui.teamdaily

import com.togger.common.WorkDayCalendar
import com.togger.common.suites.AsyncJsWordSpec
import com.togger.dto.LogEntryDto
import com.togger.dto.SearchAccountDto
import com.togger.logentry.LogEntryStatus
import com.togger.task.TaskPriority

import java.time.LocalDate
import java.util.UUID

class TeamDailyPlanTest extends AsyncJsWordSpec {

  private def member(first: String) =
    SearchAccountDto(UUID.randomUUID(), first, "Test", s"$first@test", UUID.randomUUID())
  private def task(name: String, status: String) =
    TeamDailyTaskPlan(
      UUID.randomUUID(),
      name,
      status,
      Seq(LocalDate.of(2026, 10, 19)),
      LogEntryStatus.InProgress,
      TaskPriority.Medium,
      None,
      Seq.empty,
      LocalDate.of(2026, 10, 19),
      LocalDate.of(2026, 10, 30)
    )

  private val john = member("John")
  private val mark = member("Mark")
  private val blocked = task("B", "🔴 Blocked")
  private val inProgressB = task("B", "▶️ In progress")
  private val inProgressA = task("A", "▶️ In progress")
  private val testing = task("T", "🔬 Testing")
  private val candidates = Seq(
    TeamDailyMemberPlan(john, Seq(inProgressB, blocked)),
    TeamDailyMemberPlan(mark, Seq(testing, inProgressA))
  )

  testNameFromClassName should {

    "choose every task when none was narrowed down" in { _ =>
      TeamDailyPlan.chosen(candidates, None) shouldBe candidates
    }

    "keep only the chosen tasks and drop members left without any" in { _ =>
      TeamDailyPlan.chosen(candidates, Some(Set(blocked.taskId))) shouldBe
        Seq(TeamDailyMemberPlan(john, Seq(blocked)))
    }

    "choose nothing for an empty selection" in { _ =>
      TeamDailyPlan.chosen(candidates, Some(Set.empty)) shouldBe Seq.empty
    }

    "walk through choosing members and tasks before the days" in { _ =>
      TeamDailyPlan.positions(Seq.empty) shouldBe
        Seq(TeamDailyPosition.ChooseMembers, TeamDailyPosition.ChooseTasks, TeamDailyPosition.Review)
    }

    "offer the work days after today up to the end date of the task" in { _ =>
      val friday = LocalDate.of(2026, 10, 23)
      val ending = inProgressA.copy(endDate = Some(LocalDate.of(2026, 10, 28)))
      TeamDailyPlan.upcomingDays(ending, friday, WorkDayCalendar.DefaultWorkDays) shouldBe
        List(26, 27, 28).map(LocalDate.of(2026, 10, _))
    }

    "limit the upcoming days of a task without an end date" in { _ =>
      val days = TeamDailyPlan.upcomingDays(inProgressA, LocalDate.of(2026, 10, 23), WorkDayCalendar.DefaultWorkDays)
      days.size shouldBe TeamDailyPlan.MaxUpcomingDays
      days.head shouldBe LocalDate.of(2026, 10, 26)
      TeamDailyPlan.upcomingDays(inProgressA, LocalDate.of(2026, 10, 23), Set.empty) shouldBe Nil
    }

    "leave out an upcoming day that has a saved entry or a draft" in { _ =>
      val friday = LocalDate.of(2026, 10, 23)
      val monday = LocalDate.of(2026, 10, 26)
      val saved = LogEntryDto(
        UUID.randomUUID(),
        inProgressA.taskId,
        UUID.randomUUID(),
        java.time.Instant.parse("2026-10-20T10:00:00Z"),
        UUID.randomUUID(),
        "x",
        LogEntryStatus.InProgress,
        java.time.Instant.parse("2026-10-20T10:00:00Z"),
        monday
      )
      val ending = inProgressA.copy(endDate = Some(monday.plusDays(2)), logEntries = Seq(saved))
      val draft = Map(
        TeamDailyEntryKey(john.id, ending.taskId, monday.plusDays(1)) -> TeamDailyEntryDraft(LogEntryStatus.Paused, "")
      )
      TeamDailyPlan.selectableDays(john.id, ending, friday, WorkDayCalendar.DefaultWorkDays, draft) shouldBe
        List(19, 20, 21, 22).map(LocalDate.of(2026, 10, _)) :+ monday.plusDays(2)
    }

    "offer the missing work days from the start of the task up to yesterday as past days" in { _ =>
      val tuesday = LocalDate.of(2026, 10, 27)
      TeamDailyPlan.pastDays(inProgressA, tuesday, WorkDayCalendar.DefaultWorkDays) shouldBe
        List(19, 20, 21, 22, 23, 26).map(LocalDate.of(2026, 10, _))
      val ended = inProgressA.copy(endDate = Some(LocalDate.of(2026, 10, 20)))
      TeamDailyPlan.pastDays(ended, tuesday, WorkDayCalendar.DefaultWorkDays) shouldBe
        List(19, 20).map(LocalDate.of(2026, 10, _))
    }

    "copy today's draft onto the allowed days without overwriting a draft" in { _ =>
      val today = LocalDate.of(2026, 10, 23)
      val from = TeamDailyEntryKey(john.id, inProgressA.taskId, today)
      val source = TeamDailyEntryDraft(LogEntryStatus.Blocked, "waiting")
      val mine = TeamDailyEntryDraft(LogEntryStatus.Completed, "mine")
      val monday = LocalDate.of(2026, 10, 26)
      val entries = Map(from -> source, from.copy(date = monday) -> mine)
      val result = TeamDailyPlan.applyTo(
        entries,
        from,
        Set(monday, monday.plusDays(1), monday.plusDays(2)),
        Set(monday, monday.plusDays(1))
      )
      result(from.copy(date = monday)) shouldBe mine
      result(from.copy(date = monday.plusDays(1))) shouldBe source
      result.contains(from.copy(date = monday.plusDays(2))) shouldBe false
      TeamDailyPlan.applyTo(Map.empty, from, Set(monday), Set(monday)) shouldBe Map.empty
    }

    "review and save the days of a task that were given a draft besides today" in { _ =>
      val today = LocalDate.of(2026, 10, 19)
      val later = today.plusDays(7)
      val entries = Map(
        TeamDailyEntryKey(john.id, inProgressA.taskId, later) -> TeamDailyEntryDraft(LogEntryStatus.Paused, ""),
        TeamDailyEntryKey(mark.id, inProgressA.taskId, later.plusDays(1)) -> TeamDailyEntryDraft(
          LogEntryStatus.Paused,
          ""
        )
      )
      TeamDailyPlan.daysOf(john.id, inProgressA, entries) shouldBe List(today, later)
      TeamDailyPlan.daysOf(john.id, inProgressB, Map.empty) shouldBe List(today)
    }
  }
}
