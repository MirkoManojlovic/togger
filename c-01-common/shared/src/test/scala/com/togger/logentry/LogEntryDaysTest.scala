package com.togger.logentry

import com.togger.dto.SkipReason
import com.togger.dto.SkippedLogDay
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.time.LocalDate

class LogEntryDaysTest extends AnyWordSpec with Matchers {

  private val monday = LocalDate.of(2026, 10, 5)
  private val wideStart = monday.minusDays(30)
  private val wideEnd = monday.plusDays(30)

  private def plan(
    dates: List[LocalDate],
    taskStart: LocalDate = wideStart,
    taskEnd: LocalDate = wideEnd,
    taken: Set[LocalDate] = Set.empty
  ) = LogEntryDays.plan(dates, taskStart, taskEnd, taken)

  "LogEntryDays.plan" should {
    "create one entry per picked day, oldest first and without duplicates" in {
      val result = plan(List(monday.plusDays(3), monday, monday.plusDays(3)))
      result shouldBe LogEntryDays.Plan(List(monday, monday.plusDays(3)), Nil)
    }

    "skip days that already have an entry" in {
      val taken = monday.plusDays(1)
      val result = plan(List(monday, taken, monday.plusDays(2)), taken = Set(taken))
      result.toCreate shouldBe List(monday, monday.plusDays(2))
      result.skipped shouldBe List(SkippedLogDay(taken, SkipReason.AlreadyHasEntry))
    }

    "skip days outside the task range" in {
      val result =
        plan(
          List(monday, monday.plusDays(1), monday.plusDays(2), monday.plusDays(3)),
          monday.plusDays(1),
          monday.plusDays(2)
        )
      result.toCreate shouldBe List(monday.plusDays(1), monday.plusDays(2))
      result.skipped shouldBe List(
        SkippedLogDay(monday, SkipReason.OutsideTaskRange),
        SkippedLogDay(monday.plusDays(3), SkipReason.OutsideTaskRange)
      )
    }

    "give a day that is both outside the task and taken only the outside reason" in {
      plan(List(monday), monday.plusDays(1), monday.plusDays(2), Set(monday)).skipped shouldBe
        List(SkippedLogDay(monday, SkipReason.OutsideTaskRange))
    }

    "be empty without days" in {
      plan(Nil) shouldBe LogEntryDays.Plan(Nil, Nil)
    }
  }
}
