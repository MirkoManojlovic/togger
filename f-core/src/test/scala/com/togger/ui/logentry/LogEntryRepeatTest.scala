package com.togger.ui.logentry

import com.togger.dto.CreateLogEntriesBulkResp
import com.togger.dto.SkipReason
import com.togger.dto.SkippedLogDay
import com.togger.logentry.LogEntryDays
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.time.LocalDate

class LogEntryRepeatTest extends AnyWordSpec with Matchers {

  private val monday = LocalDate.of(2026, 10, 5)

  "LogEntryRepeat.repeatUntil" should {
    "accept only a valid date after the entry's own day" in {
      LogEntryRepeat.repeatUntil("2026-10-09", monday) shouldBe Some(LocalDate.of(2026, 10, 9))
      LogEntryRepeat.repeatUntil("2026-10-05", monday) shouldBe None
      LogEntryRepeat.repeatUntil("2026-10-01", monday) shouldBe None
      LogEntryRepeat.repeatUntil("", monday) shouldBe None
      LogEntryRepeat.repeatUntil("not a date", monday) shouldBe None
    }
  }

  "LogEntryRepeat.previewText" should {
    "tell how many entries are created and how many days are skipped" in {
      val plan = LogEntryDays.Plan(List(monday), List(SkippedLogDay(monday.plusDays(1), SkipReason.NonWorkingDay)))
      LogEntryRepeat.previewText(plan, 2) shouldBe "1 log entry will be created, 1 skipped"
      LogEntryRepeat.previewText(LogEntryDays.Plan(List(monday, monday.plusDays(1)), Nil), 2) shouldBe
        "2 log entries will be created"
    }

    "warn about a range that is too long" in {
      LogEntryRepeat.previewText(LogEntryDays.Plan(Nil, Nil), 400) shouldBe "The range is longer than 366 days"
    }
  }

  "LogEntryRepeat.resultMessage" should {
    "list the skipped days by reason" in {
      val resp = CreateLogEntriesBulkResp(
        Nil,
        List(
          SkippedLogDay(monday, SkipReason.AlreadyHasEntry),
          SkippedLogDay(monday.plusDays(5), SkipReason.NonWorkingDay),
          SkippedLogDay(monday.plusDays(6), SkipReason.NonWorkingDay)
        )
      )
      LogEntryRepeat.resultMessage(resp) shouldBe
        "0 log entries saved. Skipped: 1 already had an entry, 2 not a work day"
    }

    "only count the saved entries when nothing is skipped" in {
      LogEntryRepeat.resultMessage(CreateLogEntriesBulkResp(Nil, Nil)) shouldBe "0 log entries saved"
    }
  }
}
