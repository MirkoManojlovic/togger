package com.togger.ui.logentry

import com.togger.dto.CreateLogEntriesBulkResp
import com.togger.dto.SkipReason
import com.togger.dto.SkippedLogDay
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.time.LocalDate

class LogEntryMoreDaysTest extends AnyWordSpec with Matchers {

  private val monday = LocalDate.of(2026, 10, 5)

  "LogEntryMoreDays.note" should {
    "count the days" in {
      LogEntryMoreDays.note(Set(monday)) shouldBe "This log entry will be added to 1 day"
      LogEntryMoreDays.note(Set(monday, monday.plusDays(3))) shouldBe "This log entry will be added to 2 days"
      LogEntryMoreDays.note(Set.empty) shouldBe "No day picked"
    }
  }

  "LogEntryMoreDays.resultMessage" should {
    "list the skipped days by reason" in {
      val resp = CreateLogEntriesBulkResp(
        Nil,
        List(
          SkippedLogDay(monday, SkipReason.AlreadyHasEntry),
          SkippedLogDay(monday.plusDays(1), SkipReason.OutsideTaskRange),
          SkippedLogDay(monday.plusDays(2), SkipReason.OutsideTaskRange)
        )
      )
      LogEntryMoreDays.resultMessage(resp) shouldBe
        "0 log entries saved. Skipped: 1 already had an entry, 2 outside the task"
    }

    "only count the saved entries when nothing is skipped" in {
      LogEntryMoreDays.resultMessage(CreateLogEntriesBulkResp(Nil, Nil)) shouldBe "0 log entries saved"
    }
  }
}
