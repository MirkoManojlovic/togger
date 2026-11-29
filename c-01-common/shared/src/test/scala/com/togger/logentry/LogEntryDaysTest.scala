package com.togger.logentry

import com.togger.common.WorkDayCalendar
import com.togger.dto.SkipReason
import com.togger.dto.SkippedLogDay
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.time.LocalDate

class LogEntryDaysTest extends AnyWordSpec with Matchers {

  private val monday = LocalDate.of(2026, 10, 5)
  private val workDays = WorkDayCalendar.DefaultWorkDays
  private val wideStart = monday.minusDays(30)
  private val wideEnd = monday.plusDays(30)

  private def plan(
    from: LocalDate,
    to: LocalDate,
    skipNonWorking: Boolean = true,
    taskStart: LocalDate = wideStart,
    taskEnd: LocalDate = wideEnd,
    taken: Set[LocalDate] = Set.empty
  ) = LogEntryDays.plan(from, to, skipNonWorking, workDays, taskStart, taskEnd, taken)

  "LogEntryDays.plan" should {
    "create one entry for a single day range" in {
      plan(monday, monday) shouldBe LogEntryDays.Plan(List(monday), Nil)
    }

    "skip the weekend when non-working days are skipped" in {
      val result = plan(monday, monday.plusDays(7))
      result.toCreate shouldBe (0 to 4).map(monday.plusDays(_)).toList :+ monday.plusDays(7)
      result.skipped shouldBe List(
        SkippedLogDay(monday.plusDays(5), SkipReason.NonWorkingDay),
        SkippedLogDay(monday.plusDays(6), SkipReason.NonWorkingDay)
      )
    }

    "include the weekend when non-working days are kept" in {
      plan(monday, monday.plusDays(6), skipNonWorking = false) shouldBe
        LogEntryDays.Plan((0 to 6).map(monday.plusDays(_)).toList, Nil)
    }

    "skip days that already have an entry" in {
      val taken = monday.plusDays(1)
      val result = plan(monday, monday.plusDays(2), taken = Set(taken))
      result.toCreate shouldBe List(monday, monday.plusDays(2))
      result.skipped shouldBe List(SkippedLogDay(taken, SkipReason.AlreadyHasEntry))
    }

    "skip days outside the task range" in {
      val result = plan(monday, monday.plusDays(3), taskStart = monday.plusDays(1), taskEnd = monday.plusDays(2))
      result.toCreate shouldBe List(monday.plusDays(1), monday.plusDays(2))
      result.skipped shouldBe List(
        SkippedLogDay(monday, SkipReason.OutsideTaskRange),
        SkippedLogDay(monday.plusDays(3), SkipReason.OutsideTaskRange)
      )
    }

    "give a day that is both non-working and taken only the non-working reason" in {
      val saturday = monday.plusDays(5)
      plan(saturday, saturday, taken = Set(saturday)).skipped shouldBe
        List(SkippedLogDay(saturday, SkipReason.NonWorkingDay))
    }

    "be empty for a reversed range" in {
      plan(monday, monday.minusDays(1)) shouldBe LogEntryDays.Plan(Nil, Nil)
    }
  }

  "LogEntryDays.rangeLength" should {
    "count both ends" in {
      LogEntryDays.rangeLength(monday, monday) shouldBe 1
      LogEntryDays.rangeLength(monday, monday.plusDays(6)) shouldBe 7
    }
  }
}
